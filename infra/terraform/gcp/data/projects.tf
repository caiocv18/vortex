locals {
  # Without a billing account both projects live in the BigQuery sandbox, which writes a 60-day
  # expiration on the datasets' defaults, the partitions and the views. Declaring it keeps the plan
  # free of drift. With billing those expirations stay until something clears them: null drops a
  # dataset default (the update is a PUT), and 0 clears a partition or a view, where the provider
  # keeps the old value when the attribute is left out (ADR 0008, amendment of 2026-11-23).
  sandbox               = var.billing_account == null
  day_ms                = 86400000
  sandbox_expiration_ms = local.sandbox ? 60 * local.day_ms : null
  curated_partition_ms  = local.sandbox ? 60 * local.day_ms : 0
  view_expiration_time  = local.sandbox ? null : 0
  raw_retention_ms      = var.raw_retention_days * local.day_ms

  # APIs that cost nothing to enable; the paid ones arrive with billing
  services = ["bigquery.googleapis.com", "iam.googleapis.com", "iamcredentials.googleapis.com"]

  # The budget, the kill-switch and its build, and the policy tag (datacatalog) need these on the ingestion project
  billing_services = local.sandbox ? [] : [
    "artifactregistry.googleapis.com",
    "billingbudgets.googleapis.com",
    "cloudbilling.googleapis.com",
    "cloudbuild.googleapis.com",
    "cloudfunctions.googleapis.com",
    "datacatalog.googleapis.com",
    "eventarc.googleapis.com",
    "logging.googleapis.com",
    "monitoring.googleapis.com",
    "orgpolicy.googleapis.com",
    "pubsub.googleapis.com",
    "run.googleapis.com",
    "storage.googleapis.com",
  ]

  # The Dataflow job. Compute turns on only after the folder refuses default networks (network.tf)
  dataflow_services = local.sandbox ? [] : [
    "compute.googleapis.com",
    "dataflow.googleapis.com",
    "secretmanager.googleapis.com",
  ]

  # The Spark batch: runtime 3.0 and later need the Resource Manager API, and the connector reads and
  # writes through the BigQuery Storage API
  dataproc_services = local.sandbox ? [] : [
    "bigquerystorage.googleapis.com",
    "dataproc.googleapis.com",
    "dataprocrm.googleapis.com",
  ]
}

resource "random_id" "suffix" {
  byte_length = 3
}

resource "google_folder" "vortex" {
  display_name        = "vortex"
  parent              = "organizations/${var.org_id}"
  deletion_protection = true
}

# Two projects, so the analytics side never holds the base tables: an analyst
# reads views that are authorized on the curated dataset and pays for the queries
# in the analytics project.
resource "google_project" "ingest" {
  #checkov:skip=CKV_GCP_27:Turning auto_create_network off makes Terraform enable the Compute API to delete the default network, which a project without billing can't do; compute.skipDefaultNetworkCreation on the folder keeps the default network away (network.tf)
  name                = "Vortex ingest"
  project_id          = "${var.project_prefix}-ingest-${random_id.suffix.hex}"
  folder_id           = google_folder.vortex.folder_id
  billing_account     = var.billing_account
  auto_create_network = true
  deletion_policy     = "PREVENT"
}

resource "google_project" "analytics" {
  #checkov:skip=CKV_GCP_27:Same as the ingestion project, and this one never runs compute
  name                = "Vortex analytics"
  project_id          = "${var.project_prefix}-analytics-${random_id.suffix.hex}"
  folder_id           = google_folder.vortex.folder_id
  billing_account     = var.billing_account
  auto_create_network = true
  deletion_policy     = "PREVENT"
}

# Data Access audit logs for every service: who read or wrote what, and who acted as
# which service account. BigQuery logs data access on its own; this adds the rest,
# impersonation included. A few MB a month, inside the Cloud Logging free tier.
resource "google_project_iam_audit_config" "ingest" {
  project = google_project.ingest.project_id
  service = "allServices"

  dynamic "audit_log_config" {
    for_each = ["ADMIN_READ", "DATA_READ", "DATA_WRITE"]
    content {
      log_type = audit_log_config.value
    }
  }
}

resource "google_project_iam_audit_config" "analytics" {
  project = google_project.analytics.project_id
  service = "allServices"

  dynamic "audit_log_config" {
    for_each = ["ADMIN_READ", "DATA_READ", "DATA_WRITE"]
    content {
      log_type = audit_log_config.value
    }
  }
}

resource "google_project_service" "ingest" {
  for_each = toset(local.services)

  project            = google_project.ingest.project_id
  service            = each.value
  disable_on_destroy = false
}

resource "google_project_service" "analytics" {
  for_each = toset(local.services)

  project            = google_project.analytics.project_id
  service            = each.value
  disable_on_destroy = false
}

resource "google_project_service" "ingest_billing" {
  for_each = toset(local.billing_services)

  project            = google_project.ingest.project_id
  service            = each.value
  disable_on_destroy = false
}

resource "google_project_service" "dataflow" {
  for_each = toset(local.dataflow_services)

  project            = google_project.ingest.project_id
  service            = each.value
  disable_on_destroy = false

  depends_on = [google_org_policy_policy.skip_default_network]
}

resource "google_project_service" "dataproc" {
  for_each = toset(local.dataproc_services)

  project            = google_project.ingest.project_id
  service            = each.value
  disable_on_destroy = false

  depends_on = [google_org_policy_policy.skip_default_network]
}
