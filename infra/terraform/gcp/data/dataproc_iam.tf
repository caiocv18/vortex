# Grants of the Spark batch (ADR 0008, Dataproc amendment). The launcher submits and may act only as
# dataproc-worker; the batch reads one curated table and writes one dataset. Neither holds dataproc.admin,
# nor dataproc.worker, which carries object read, write and delete on every bucket of the project.

# From runtime 3.0 a batch runs with the submitter's credentials unless it asks for SERVICE_ACCOUNT, as
# dataproc.sh does. Then the account needs the node role and the Resource Manager node role, as the
# Dataproc IAM page asks; the second is filed among the service agent roles, and is what lets the nodes
# heartbeat, mint their tokens and write logs and metrics.
resource "google_project_iam_member" "dataproc_worker_node" {
  for_each = local.sandbox ? toset([]) : toset([
    "roles/dataproc.serverlessNode",
    "roles/dataprocrm.nodeServiceAgent",
  ])

  project = google_project.ingest.project_id
  role    = each.value
  member  = google_service_account.dataproc_worker.member
}

# The first batch (2026-12-04) started its VMs, and their node agent got a 403 from the metadata server for
# dataproc-worker's token ("not allowed to be used on this VM"), with the grants above in place. The
# documentation asks these only when the account lives in another project; they are the ones that let
# the service agents attach the account to a VM and mint its tokens.
resource "google_service_account_iam_member" "dataproc_agents_use_worker" {
  for_each = local.sandbox ? {} : {
    dataproc_user  = { role = "roles/iam.serviceAccountUser", agent = "dataproc-accounts" }
    dataproc_token = { role = "roles/iam.serviceAccountTokenCreator", agent = "dataproc-accounts" }
    compute_token  = { role = "roles/iam.serviceAccountTokenCreator", agent = "compute-system" }
  }

  service_account_id = google_service_account.dataproc_worker.name
  role               = each.value.role
  member             = "serviceAccount:service-${google_project.ingest.number}@${each.value.agent}.iam.gserviceaccount.com"
}

# The Storage Read API opens a read session in the project; readSessionUser can't be granted lower
resource "google_project_iam_member" "dataproc_worker_reads_sessions" {
  count = local.billing

  project = google_project.ingest.project_id
  role    = "roles/bigquery.readSessionUser"
  member  = google_service_account.dataproc_worker.member
}

# One table, not the dataset: curated_user_events stays out of reach. A table policy does not touch the
# dataset's access list, so the authorized views keep theirs.
resource "google_bigquery_table_iam_member" "dataproc_worker_reads_movements" {
  count = local.billing

  project    = google_project.ingest.project_id
  dataset_id = google_bigquery_dataset.curated.dataset_id
  table_id   = google_bigquery_table.base["curated_movements"].table_id
  role       = "roles/bigquery.dataViewer"
  member     = google_service_account.dataproc_worker.member
}

# WRITER could also create tables, here only: the connector's CREATE_NEVER does not guard a direct write,
# so this dataset is the limit, and the job refuses to write when the table is missing
resource "google_bigquery_dataset_access" "dataproc_worker_writes" {
  count = local.billing

  project       = google_project.ingest.project_id
  dataset_id    = google_bigquery_dataset.spark[0].dataset_id
  role          = "WRITER"
  user_by_email = google_service_account.dataproc_worker.email
}

resource "google_storage_bucket_iam_member" "dataproc_worker_reads_deps" {
  count = local.billing

  bucket = google_storage_bucket.dataproc_deps[0].name
  role   = "roles/storage.objectViewer"
  member = google_service_account.dataproc_worker.member
}

# What submitting, following and cancelling a batch takes, plus listing sessions for `dataproc.sh clean`.
# dataproc.serverlessEditor also runs interactive sessions and writes Spark application data.
resource "google_project_iam_custom_role" "dataproc_submitter" {
  count = local.billing

  project     = google_project.ingest.project_id
  role_id     = "vortexDataprocSubmitter"
  title       = "Vortex Dataproc submitter"
  description = "Submits, follows and cancels Serverless for Apache Spark batches."
  permissions = [
    "dataproc.batches.cancel",
    "dataproc.batches.create", # NOSONAR(terraform:S6408) submitting is this permission, and the batch runs only as dataproc-worker, the one account the launcher may act as; accepted risk
    "dataproc.batches.delete",
    "dataproc.batches.get",
    "dataproc.batches.list",
    "dataproc.operations.get",
    "dataproc.sessions.list",
  ]
}

resource "google_project_iam_member" "launcher_submits_batches" {
  count = local.billing

  project = google_project.ingest.project_id
  role    = google_project_iam_custom_role.dataproc_submitter[0].id
  member  = google_service_account.pipeline_launcher.member
}

resource "google_service_account_iam_member" "launcher_acts_as_dataproc_worker" {
  count = local.billing

  service_account_id = google_service_account.dataproc_worker.name
  role               = "roles/iam.serviceAccountUser"
  member             = google_service_account.pipeline_launcher.member
}

# Uploading reads the bucket first (storage.buckets.get), which no object role carries
resource "google_storage_bucket_iam_member" "launcher_deps" {
  for_each = local.sandbox ? toset([]) : toset(["roles/storage.objectUser", "roles/storage.legacyBucketReader"])

  bucket = google_storage_bucket.dataproc_deps[0].name
  role   = each.value
  member = google_service_account.pipeline_launcher.member
}
