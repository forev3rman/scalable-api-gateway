# Gateway Runbook

Operational procedures for deploying, verifying, scaling, troubleshooting, and rolling back `gateway-gateway` (`dev.kev.gateway`) on Kubernetes (`kind` cluster `gateway-dev`, namespace `gateway`) with Helm and ArgoCD GitOps.

## Deploy & Sync

1. Lint and install/upgrade the Helm chart:

```powershell
helm lint helm/gateway
helm upgrade --install gateway helm/gateway `
  --namespace gateway --create-namespace `
  --set image.repository=ghcr.io/<your-user>/gateway `
  --set image.tag=0.1.0
