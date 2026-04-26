#terraform {
#  backend "s3" {
#    bucket         = "tfstate-bucket-809918852295"
#    key            = "globalstore/dev/terraform.tfstate"
#    region         = "ap-south-1"
#    profile        = "Globalstore"
#    dynamodb_table = "terraform-locks"
#    encrypt        = true
#  }
#}

