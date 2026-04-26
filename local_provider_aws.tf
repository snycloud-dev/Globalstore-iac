
provider "aws" {
  profile = terraform.workspace
  region  = var.aws_region

  default_tags {
    tags = {
      ManagedBy        = "gst-glo-dev-terraform"
      ManagedByVersion = var.current_version
    }
  }
  # add endpoints link here of resources used

}
