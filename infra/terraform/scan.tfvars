# Variables for the static checks only (scripts/check-terraform.sh): no plan or apply ever reads this file.
#
# Most of what these stacks can create is off by default, and tflint and checkov skip a resource whose count is
# zero: with the defaults, an instance with IMDSv1 or an unencrypted disk would pass. So everything is on here, with
# made-up values. A new variable that turns resources on needs its line here, or those resources go unchecked.

# demo: the instance, its volume attachment, its DNS name and its nightly stop
demo_enabled = true

# site: the /api route to the instance
api_enabled = true

# gcp/data: the two required variables, then what needs billing (buckets, network, secret, kill-switch, budgets)
org_id            = "123456789012"
operator_member   = "user:operator@example.com"
billing_account   = "000000-000000-000000"
alert_email       = "alerts@example.com"
email_test_budget = true

# foundation: a required variable, and the TXT record of the domain
budget_alert_emails = ["alerts@example.com"]
apex_txt_records    = ["example"]
