variable "domain_name" {
  description = "Apex domain of the public hosted zone created by the foundation stack. The inventory app is served at the apex."
  type        = string
  default     = "caiocv.dev"

  validation {
    condition     = can(regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,}$", var.domain_name))
    error_message = "Use a lowercase apex domain such as example.dev, without a trailing dot."
  }
}

variable "login_subdomain" {
  description = "Label of the subdomain that serves the login app (login.<domain_name>). The certificate covers it through its *.<domain_name> name."
  type        = string
  default     = "login"

  validation {
    condition     = can(regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$", var.login_subdomain))
    error_message = "Give a single lowercase DNS label such as login, without dots."
  }
}

variable "api_enabled" {
  description = "Whether /api/* on both hosts goes to the demo instance. Off until the list in ../README.md, section \"API route\", is done, and first of all until the origin has a certificate. It also turns the content security policy from Report-Only into an enforced one."
  type        = bool
  default     = false
}

variable "origin_verify_secret" {
  description = "Value of the X-Origin-Verify header, by which the origin tells these distributions from any other: the same as /vortex/prd/ORIGIN_VERIFY_SECRET. Needed only with api_enabled. It stays in the state (ADR 0007)."
  type        = string
  default     = null
  sensitive   = true

  # The rule that render-env.sh applies on the instance: the gateway writes the value inside a string of nginx.
  validation {
    condition     = !var.api_enabled || can(regex("^[A-Za-z0-9_-]{32,}$", var.origin_verify_secret))
    error_message = "With api_enabled, give at least 32 letters, digits, - or _ (openssl rand -hex 32)."
  }
}
