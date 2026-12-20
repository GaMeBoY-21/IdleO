# Production's server as an EC2 instance in Mumbai, when IDLEO_SERVER_PROVIDER is aws (ADR 0080). What isn't AWS's own way of
# doing it (how the server sets itself up, its checks, its DNS) is shared with digitalocean.tf.

locals {
  aws_region = "ap-south-1"
  # While the server is at DigitalOcean, or the keys are made up, nothing is asked of AWS.
  ask_aws = local.provider == "aws" && !var.made_up_keys ? 1 : 0
}

provider "aws" {
  region     = local.aws_region
  access_key = local.provider == "aws" ? var.aws_access_key_id : "unused"
  secret_key = local.provider == "aws" ? var.aws_secret_access_key : "unused"

  skip_credentials_validation = local.ask_aws == 0
  skip_requesting_account_id  = local.ask_aws == 0
  skip_metadata_api_check     = true
}

# Ubuntu 24.04 from Canonical itself, by the parameter it publishes its newest image's id in.
data "aws_ssm_parameter" "ubuntu" {
  count = local.ask_aws
  name  = "/aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id"
}

# Not every zone of Mumbai has every type.
data "aws_ec2_instance_type_offerings" "zones" {
  count         = local.ask_aws
  location_type = "availability-zone"

  filter {
    name   = "instance-type"
    values = [var.aws_instance_type]
  }
}

# --- The network: one subnet with a way out, IPv4 only, as the droplet is ----------------------------------------------
# Its addresses are in a range no pod may reach (networkPolicy.internetExcept, deploy/clusters/production/idleo/values.yaml)
# and that neither k3s (10.42 and 10.43) nor Tailscale (100.64) uses.

resource "aws_vpc" "production" {
  count      = local.on_aws
  cidr_block = "172.20.0.0/24"
  tags       = { Name = local.server_name }
}

resource "aws_subnet" "production" {
  count             = local.on_aws
  vpc_id            = aws_vpc.production[0].id
  cidr_block        = aws_vpc.production[0].cidr_block
  availability_zone = try(sort(data.aws_ec2_instance_type_offerings.zones[0].locations)[0], "${local.aws_region}a")
  tags              = { Name = local.server_name }

  lifecycle {
    # The server stays where it was made.
    ignore_changes = [availability_zone]
  }
}

resource "aws_internet_gateway" "production" {
  count  = local.on_aws
  vpc_id = aws_vpc.production[0].id
  tags   = { Name = local.server_name }
}

resource "aws_route_table" "production" {
  count  = local.on_aws
  vpc_id = aws_vpc.production[0].id
  tags   = { Name = local.server_name }

  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.production[0].id
  }
}

resource "aws_route_table_association" "production" {
  count          = local.on_aws
  subnet_id      = aws_subnet.production[0].id
  route_table_id = aws_route_table.production[0].id
}

# The server's address is on its network interface before the server is there, so its first boot has the internet from its
# first moment; and it stays the same if the server is ever made again.
resource "aws_network_interface" "production" {
  count           = local.on_aws
  subnet_id       = aws_subnet.production[0].id
  security_groups = [aws_security_group.production[0].id]
  tags            = { Name = local.server_name }
}

resource "aws_eip" "production" {
  count      = local.on_aws
  domain     = "vpc"
  tags       = { Name = local.server_name }
  depends_on = [aws_internet_gateway.production]
}

resource "aws_eip_association" "production" {
  count                = local.on_aws
  allocation_id        = aws_eip.production[0].id
  network_interface_id = aws_network_interface.production[0].id
}

# --- The server --------------------------------------------------------------------------------------------------------

resource "aws_key_pair" "operator" {
  count      = local.on_aws
  key_name   = local.server_name
  public_key = var.ssh_public_key
}

resource "aws_instance" "production" {
  count         = local.on_aws
  ami           = try(data.aws_ssm_parameter.ubuntu[0].insecure_value, "ami-00000000000000000")
  instance_type = var.aws_instance_type
  key_name      = aws_key_pair.operator[0].key_name
  tags          = { Name = local.server_name }
  # Compressed: AWS takes at most 16 KB, and it is 24. cloud-init reads either.
  user_data_base64 = base64gzip(local.user_data)

  primary_network_interface {
    network_interface_id = aws_network_interface.production[0].id
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = var.aws_disk_gb
    encrypted   = true
    tags        = { Name = local.server_name }
  }

  # The metadata address answers only a caller with a session token, and not from a pod, which is a hop further away. It
  # would have no keys to give: the server has no IAM role.
  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
    http_protocol_ipv6          = "disabled"
    instance_metadata_tags      = "disabled"
  }

  # Nor can the console terminate it, until this is turned off.
  disable_api_termination = true

  lifecycle {
    # It holds the database: never destroyed or made again by an apply. A change to what it's told as it's made doesn't
    # reach a server that is already running (docs/runbooks/going-online.md, "Changing the server").
    prevent_destroy = true
    ignore_changes  = [user_data_base64, key_name, ami]
  }

  depends_on = [aws_eip_association.production, aws_route_table_association.production]
}

# The way in when the network is gone (docs/runbooks/going-online.md, "In an emergency"): off for the whole account until
# someone needs it and turns it on in the console. The next apply turns it off again.
resource "aws_ec2_serial_console_access" "production" {
  count   = local.on_aws
  enabled = false
}
