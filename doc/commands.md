###Check active aws account :
aws sts get-caller-identity

### Check aws accounts access and secret files

$ cat ~/.aws/credentials
$ nano ~/.aws/credential # to edit credentials


### list number of aws profile 
$ aws configure list-profiles

### export the profile you want to use currently 

$ export AWS_PROFILE=Globalstore
$ aws sts get-caller-identity --profile Globalstore
$ echo $AWS_PROFILE
$ unset AWS_PROFILE # use it if you want to remove the aws profile name

### terrafor commands
terraform plan -var-file="globalstore-dev.tfvars" -out="global.tfplan"
terraform apply "global.tfplan"
terraform destroy -var-file="globalstore-dev.tfvars"
terraform workspace show
terraform workspace select Globalstore

### docker build and push to ecr using docker commands in the root dir

docker login -u username -p password
cat ~/.docker/config.json
docker info | grep username
aws ecr get-login-password --region ap-south-1 --profile gst-glo-dev | docker login --username AWS --password-stdin 809918852295.dkr.ecr.ap-south-1.amazonaws.com
'''docker build -t <account-id>.dkr.ecr.<region>.amazonaws.com/<repo-name>:<tag> <path-to-service>
docker push <account-id>.dkr.ecr.<region>.amazonaws.com/<repo-name>:<tag>'''

# docker build 

docker build -f ./docker/services/cart/gst-glo-dev-cart.Dockerfile -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-cart:latest ./docker/services/cart
docker build -f ./docker/services/catalog/gst-glo-dev-catalog.Dockerfile -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-catalog:latest ./docker/services/catalog
docker build -f ./docker/services/checkout/gst-glo-dev-checkout.Dockerfile -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-checkout:latest ./docker/services/checkout

# dcoekr push

docker push 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-cart:latest
docker push 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-catalog:latest
docker push 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-checkout:latest
$ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f ./docker/services/cart/gst-glo-dev-cart.Dockerfile \
  -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-cart:latest \
  ./docker/services/cart

$ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f ./docker/services/catalog/gst-glo-dev-catalog.Dockerfile \
  -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-catalog:latest \
  ./docker/services/catalog

$ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f ./docker/services/checkout/gst-glo-dev-checkout.Dockerfile \
  -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-checkout:latest \
  ./docker/services/checkout

# To force deploy / update the cluster 
aws ecs update-service --cluster gst-glo-dev-cluster --service gst-glo-dev-cart-blue --force-new-deployment --region ap-south-1
aws ecs update-service --cluster gst-glo-dev-cluster --service gst-glo-dev-catalog-blue --force-new-deployment --region ap-south-1
aws ecs update-service --cluster gst-glo-dev-cluster --service gst-glo-dev-checkout-blue --force-new-deployment --region ap-south-1

# Discribe task status
$ aws ecs describe-tasks   --cluster gst-glo-dev-cluster   --region ap-south-1   --profile globalstore   --tasks $(aws ecs list-tasks \
    --cluster gst-glo-dev-cluster \
    --desired-status STOPPED \
    --region ap-south-1 \
    --profile globalstore \
    --query 'taskArns[0]' \
    --output text)   --query 'tasks[0].{
    StoppedReason:stoppedReason,
    ExitCode:containers[0].exitCode,
    ContainerReason:containers[0].reason
  }'   --output table
-----------------------------------------------------------------------
|                            DescribeTasks                            |
+------------------+-----------+--------------------------------------+
|  ContainerReason | ExitCode  |            StoppedReason             |
+------------------+-----------+--------------------------------------+
|  None            |  1        |  Essential container in task exited  |
+------------------+-----------+--------------------------------------+

# Task running status for cluster
$ aws ecs describe-services   --cluster gst-glo-dev-cluster   --services gst-glo-dev-cart-blue   --region ap-south-1   --profile globalstore   --query 'services[0].{
    Status:status,
    Running:runningCount,
    Pending:pendingCount,
    Desired:desiredCount
  }'   --output table
---------------------------------------------
|             DescribeServices              |
+---------+-----------+-----------+---------+
| Desired |  Pending  |  Running  | Status  |
+---------+-----------+-----------+---------+
|  2      |  0        |  1        |  ACTIVE |

# update ecs after make new changes

$ for SERVICE in cart-blue catalog-blue checkout-blue; do
  aws ecs update-service \
    --cluster gst-glo-dev-cluster \
    --service gst-glo-dev-$SERVICE \
    --force-new-deployment \
    --region ap-south-1 \
    --profile Globalstore
  echo "✅ $SERVICE redeployed"
done

$ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f ./docker/services/checkout/gst-glo-dev-checkout.Dockerfile \
  -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-checkout:latest \
  ./docker/services/cart

$ $ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f ./docker/services/catalog/gst-glo-dev-catalog.Dockerfile \
  -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-catalog:latest \
  ./docker/services/catalog

$ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f ./docker/services/checkout/gst-glo-dev-checkout.Dockerfile \
  -t 809918852295.dkr.ecr.ap-south-1.amazonaws.com/gst-glo-dev-checkout:latest \
  ./docker/services/checkout


# docker test build 

$ docker build \
  --platform linux/amd64 \
  --no-cache \
  -f docker/services/cart/gst-glo-dev-cart.Dockerfile \
  -t test-cart \
  ./docker/services/cart

$ docker run --rm -p 8081:8081 test-cart

# REmoving bom in the docker files (conf)

$ for SERVICE in cart catalog checkout; do
  python3 -c "
import sys
path = 'docker/services/$SERVICE/default.conf'
with open(path, 'rb') as f:
    content = f.read()
if content.startswith(b'\xef\xbb\xbf'):
    content = content[3:]
    print('✅ BOM removed from $SERVICE/default.conf')
else:
    print('ℹ️  No BOM in $SERVICE/default.conf')
with open(path, 'wb') as f:
    f.write(content)
"
done
ℹ️  No BOM in cart/default.conf
ℹ️  No BOM in catalog/default.conf
ℹ️  No BOM in checkout/default.conf

step 1 : Go to services cart/catalog/checlout
step 2 : $ hexdump -C default.conf | head -3
00000000  ef bb bf 73 65 72 76 65  72 20 7b 0a 20 20 6c 69  |...server {.  li|
00000010  73 74 65 6e 20 38 30 38  30 20 64 65 66 61 75 6c  |sten 8080 defaul|
00000020  74 5f 73 65 72 76 65 72  3b 0a 20 20 73 65 72 76  |t_server;.  serv|

$ sed -i '1s/^\xEF\xBB\xBF//' default.conf

$ hexdump -C default.conf | head -3
00000000  73 65 72 76 65 72 20 7b  0a 20 20 6c 69 73 74 65  |server {.  liste|
00000010  6e 20 38 30 38 30 20 64  65 66 61 75 6c 74 5f 73  |n 8080 default_s|
00000020  65 72 76 65 72 3b 0a 20  20 73 65 72 76 65 72 5f  |erver;.  server_|

$ for SERVICE in cart catalog checkout; do   echo "=== $SERVICE ===";   file docker/services/$SERVICE/default.conf
done
=== cart ===
docker/services/cart/default.conf: ASCII text, with CRLF, LF line terminators
=== catalog ===
docker/services/catalog/default.conf: ASCII text, with CRLF, LF line terminators
=== checkout ===
docker/services/checkout/default.conf: ASCII text, with CRLF, LF line terminators

$ for SERVICE in cart-blue cart-green \
               catalog-blue catalog-green \
               checkout-blue checkout-green; do
  aws ecs update-service \
    --cluster gst-glo-dev-cluster \
    --service gst-glo-dev-$SERVICE \
    --force-new-deployment \
    --region ap-south-1 \
    --profile Globalstore
  echo "✅ $SERVICE updated"
done


### jenkins install

cd /mnt/d
java -jar jenkins.war --httpPort=8080
# get the message like "2026-06-14 16:55:00.464+0000 [id=40]    INFO    hudson.lifecycle.Lifecycle#onReady: Jenkins is fully up and running"
# http://localhost:8080/

# Option 1
cat ~/.jenkins/secrets/initialAdminPassword

# Option 2
sudo cat /root/.jenkins/secrets/initialAdminPassword


