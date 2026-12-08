# Reproducible VHS demo recording Terraform stack check, custom metric ingestion,
# CloudWatch alarm triggering, and SNS->SQS alert payload verification.
Output project/docs/assets/demo.gif

Set Shell "bash"
Set FontSize 14
Set Width 1200
Set Height 720
Set Padding 16
Set Theme "Catppuccin Mocha"
Set TypingSpeed 20ms

Hide
Type `[ -d project ] && cd project; export PATH="$HOME/.local/bin:$PATH" PS1='p5> '; clear`
Enter
Wait+Line@10s /^p5>$/
Show

Type "terraform -chdir=infra apply -auto-approve -refresh=false"
Enter
Wait+Line@45s /^p5>$/
Sleep 1500ms

Type "awslocal cloudwatch get-dashboard --dashboard-name Production | jq '{DashboardName, Widgets: (.DashboardBody | fromjson | .widgets | length)}'"
Enter
Wait+Line@20s /^p5>$/
Sleep 1500ms

Type "awslocal cloudwatch put-metric-data --namespace Project5/Application --metric-name document.upload.count --value 1 --unit Count --dimensions Service=project5-backend,Environment=production"
Enter
Wait+Line@20s /^p5>$/

Type "awslocal cloudwatch list-metrics --namespace Project5/Application | jq '.Metrics[].MetricName'"
Enter
Wait+Line@20s /^p5>$/
Sleep 1500ms

Type "./scripts/simulate-load.sh"
Enter
Wait+Line@150s /^p5>$/
Sleep 2500ms

Type "awslocal cloudwatch describe-alarms | jq '.MetricAlarms[] | {AlarmName, StateValue}'"
Enter
Wait+Line@20s /^p5>$/
Sleep 2s
