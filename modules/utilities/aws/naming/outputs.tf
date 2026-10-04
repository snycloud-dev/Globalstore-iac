output "default_name" {
  description = "Default resource name prefix"
  value       = local.default_name
}

output "tags" {
  description = "Default tags generated from the naming inputs"
  value       = local.default_tags
}
