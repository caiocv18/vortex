# Plans the stack against mocked providers, with and without billing: no credentials and nothing created on
# Google Cloud. `terraform validate` alone knows no variable, so it never opens the schemas of data/schemas that bigquery.tf
# reads, and it lets a missing or broken one pass.
mock_provider "google" {}

mock_provider "google" {
  alias = "billing"
}

variables {
  org_id          = "123456789012"
  operator_member = "user:operator@example.com"
}

run "without_billing" {
  command = plan

  # Over the terraform.tfvars of whoever runs this, which terraform test reads too
  variables {
    billing_account = null
  }

  assert {
    condition     = length(google_storage_bucket.landing) == 0 && length(google_cloudfunctions2_function.kill_switch) == 0
    error_message = "Without a billing account nothing that costs money may be planned."
  }
}

run "with_billing" {
  command = plan

  variables {
    billing_account = "000000-000000-000000"
    alert_email     = "alerts@example.com"
  }

  assert {
    condition     = length(google_storage_bucket.landing) == 1 && length(google_cloudfunctions2_function.kill_switch) == 1
    error_message = "With a billing account the pipeline's buckets and the kill-switch must be planned."
  }
}
