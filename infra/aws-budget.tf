# The money guard while AWS's free credit pays for the server (ADR 0080; docs/runbooks/going-online.md, "AWS's credit").
#
# A budget counts credits as money off unless it is told not to: while credit pays the whole bill, one left at its
# defaults sees nothing spent and says nothing, until the first bill. So the first budget leaves credits and refunds out and adds up
# what everything costs at full price since the account began; the second counts what is left to pay after them.

resource "aws_budgets_budget" "credit" {
  count        = local.on_aws
  name         = "idleo-credit-used"
  budget_type  = "COST"
  limit_amount = "200"
  limit_unit   = "USD"
  # One sum over the credit's whole life, not one that starts again each month or year.
  time_unit         = "CUSTOM"
  time_period_start = "2026-12-01_00:00"
  time_period_end   = "2027-12-31_00:00"

  cost_types {
    include_credit = false
    include_refund = false
  }

  # $50, $100, $150 and $180. The first two come before even the smaller credit, the $100 everyone starts with, is gone.
  dynamic "notification" {
    for_each = [25, 50, 75, 90]
    content {
      notification_type          = "ACTUAL"
      comparison_operator        = "GREATER_THAN"
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      subscriber_email_addresses = [var.alerts_to]
    }
  }
}

resource "aws_budgets_budget" "charged" {
  count        = local.on_aws
  name         = "idleo-charged"
  budget_type  = "COST"
  limit_amount = "1"
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  cost_types {
    include_credit = true
    include_refund = true
  }

  notification {
    notification_type          = "ACTUAL"
    comparison_operator        = "GREATER_THAN"
    threshold                  = 100
    threshold_type             = "PERCENTAGE"
    subscriber_email_addresses = [var.alerts_to]
  }
}
