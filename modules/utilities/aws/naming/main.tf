locals {
  instance_segment = format("%02d", var.instance_number)
  name_segments = compact([
    lower(var.org_code),
    lower(var.platform_code),
    lower(var.environment_code),
    length(var.zone) > 0 ? lower(var.zone) : null,
    length(var.suffix) > 0 ? lower(var.suffix) : null
  ])

  default_name = join("-", local.name_segments)

  default_tags = merge(
    {
      NamePrefix   = local.default_name
      Organization = lower(var.org_code)
      Platform     = lower(var.platform_code)
      Environment  = lower(var.environment_code)
      Stack        = lower(var.stack_code)
      Instance     = local.instance_segment
    },
    var.extra_tags
  )
}
