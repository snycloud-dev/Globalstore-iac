# IAM policy document for networking resources (no hardcoded ARNs)
# Uses tag-based scoping so it stays flexible across accounts/regions.

data "aws_iam_policy_document" "networking" {
  statement {
    sid    = "NetworkingReadWrite"
    effect = "Allow"

    actions = [
      "ec2:CreateVpc",
      "ec2:DeleteVpc",
      "ec2:ModifyVpcAttribute",
      "ec2:DescribeVpcs",
      "ec2:CreateSubnet",
      "ec2:DeleteSubnet",
      "ec2:ModifySubnetAttribute",
      "ec2:DescribeSubnets",
      "ec2:CreateInternetGateway",
      "ec2:DeleteInternetGateway",
      "ec2:AttachInternetGateway",
      "ec2:DetachInternetGateway",
      "ec2:DescribeInternetGateways",
      "ec2:AllocateAddress",
      "ec2:ReleaseAddress",
      "ec2:DescribeAddresses",
      "ec2:CreateNatGateway",
      "ec2:DeleteNatGateway",
      "ec2:DescribeNatGateways",
      "ec2:CreateRouteTable",
      "ec2:DeleteRouteTable",
      "ec2:CreateRoute",
      "ec2:DeleteRoute",
      "ec2:AssociateRouteTable",
      "ec2:DisassociateRouteTable",
      "ec2:DescribeRouteTables",
      "ec2:DescribeAvailabilityZones",
      "ec2:CreateTags",
      "ec2:DeleteTags"
    ]

    resources = ["*"]

    condition {
      test     = "StringEqualsIfExists"
      variable = "aws:ResourceTag/Project"
      values   = [var.project_name]
    }

    condition {
      test     = "StringEqualsIfExists"
      variable = "aws:ResourceTag/Environment"
      values   = [var.environment]
    }
  }
}

output "networking_policy_json" {
  description = "JSON policy for networking module permissions"
  value       = data.aws_iam_policy_document.networking.json
}

resource "aws_cloudformation_stack" "networking_iam_policy" {
  name         = "${var.project_name}-${var.environment}-networking-iam"
  capabilities = ["CAPABILITY_NAMED_IAM"]

  template_body = jsonencode({
    AWSTemplateFormatVersion = "2010-09-09"
    Description              = "Networking IAM managed policy (tag-scoped, no hardcoded ARNs)"
    Resources = {
      NetworkingManagedPolicy = {
        Type = "AWS::IAM::ManagedPolicy"
        Properties = {
          ManagedPolicyName = "${var.project_name}-${var.environment}-networking"
          PolicyDocument    = jsondecode(data.aws_iam_policy_document.networking.json)
        }
      }
    }
    Outputs = {
      NetworkingPolicyArn = {
        Value = { Ref = "NetworkingManagedPolicy" }
      }
    }
  })
}

output "networking_policy_arn" {
  description = "Managed policy ARN created via CloudFormation"
  value       = aws_cloudformation_stack.networking_iam_policy.outputs["NetworkingPolicyArn"]
}
