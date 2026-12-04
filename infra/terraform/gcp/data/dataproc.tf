# Network, bucket and table of the Spark batch (ADR 0008, Dataproc amendment). Who reaches what is in
# dataproc_iam.tf. The batch runs on runtime 4.0 of Serverless for Apache Spark (data/scripts/dataproc.sh).

# Its own range in the network of the Dataflow workers, still with no firewall rule of ours: from runtime 3.0
# the service adds a system firewall policy to the subnetwork that lets the batch's VMs talk to each other on
# every port, matched by secure tags it holds, and nothing else in. The batch's VMs have internal addresses
# only, so they reach Google APIs through Private Google Access. Three VMs (a driver and two executors, no
# autoscaling) fit the 12 usable addresses of a /28.
resource "google_compute_subnetwork" "dataproc" { # NOSONAR(terraform:S6258) same reason as the CKV_GCP_26 skip below; accepted risk
  #checkov:skip=CKV_GCP_26:Flow logs are billed per volume, and three VMs of a 10-minute batch have nothing to show; Data Access audit logs already record their API calls
  #checkov:skip=CKV_GCP_76:IPv4 only, the subnetwork has no IPv6 range
  count = local.billing

  project                  = google_project.ingest.project_id
  region                   = var.region
  name                     = "vortex-dataproc-${var.region}"
  network                  = google_compute_network.dataflow[0].id
  ip_cidr_range            = "10.10.0.16/28"
  private_ip_google_access = true
}

# gcloud uploads the job's main file and its package here (--deps-bucket); runtime 4.0 keeps no staging
# bucket. Only code, never data: still, the script empties it after each batch, and the rule covers a
# script that died first.
resource "google_storage_bucket" "dataproc_deps" { # NOSONAR(terraform:S6258,terraform:S6412) same reasons as the two checkov skips below; accepted risk
  #checkov:skip=CKV_GCP_62:Data Access audit logs already record who read or wrote each object; access logs would be a second copy to keep
  #checkov:skip=CKV_GCP_78:The objects are rebuilt from the repository on every batch; versions would only keep stale code
  count = local.billing

  project                     = google_project.ingest.project_id
  name                        = "${google_project.ingest.project_id}-dataproc-deps"
  location                    = var.region
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"

  soft_delete_policy {
    retention_duration_seconds = 0
  }

  lifecycle_rule {
    condition {
      age = 1
    }
    action {
      type = "Delete"
    }
  }

  lifecycle_rule {
    condition {
      age = 1
    }
    action {
      type = "AbortIncompleteMultipartUpload"
    }
  }

  depends_on = [google_project_service.ingest_billing]
}

# Aggregates only, no person: the batch reads curated_movements without user_key. Kept apart from
# vortex_curated, so the views authorized there never reach it, and so the batch's write grant is this
# dataset and nothing else.
resource "google_bigquery_dataset" "spark" {
  #checkov:skip=CKV_GCP_81:A customer managed key needs Cloud KMS, billed every month; data is encrypted at rest with Google-managed keys
  count = local.billing

  project       = google_project.ingest.project_id
  dataset_id    = "vortex_spark"
  friendly_name = "Vortex Spark aggregates"
  description   = "Written by the Dataproc batch of data/spark: movements per day, product and type, no user. Each batch appends a full snapshot; read the newest run_id."
  location      = var.region

  depends_on = [google_project_service.ingest]
}

resource "google_bigquery_table" "spark_daily_movements" {
  #checkov:skip=CKV_GCP_80:A customer managed key needs Cloud KMS, billed every month; data is encrypted at rest with Google-managed keys
  count = local.billing

  project             = google_project.ingest.project_id
  dataset_id          = google_bigquery_dataset.spark[0].dataset_id
  table_id            = "daily_product_movements"
  description         = "Schema in data/schemas/spark_daily_movements.json. The batch appends through the Storage Write API and checks this schema before writing."
  schema              = file("${local.schemas}/spark_daily_movements.json")
  clustering          = ["run_id", "product_id"]
  deletion_protection = true

  time_partitioning {
    type  = "DAY"
    field = "movement_date"
  }
}
