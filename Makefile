SHELL := /bin/bash
COMPOSE_FILE := docker-compose.yml
TF_DIR := infra
BACKEND_POM := backend/pom.xml
LOCALSTACK_HEALTH_URL := http://localhost:4566/_localstack/health

.PHONY: help up down health tf-init tf-apply tf-destroy test burn-rebuild

help:
	@echo "Available targets:"
	@echo "  up            Start LocalStack container in detached mode"
	@echo "  down          Stop and remove LocalStack container and volumes"
	@echo "  health        Query LocalStack service health endpoint"
	@echo "  tf-init       Initialize Terraform in $(TF_DIR)"
	@echo "  tf-apply      Apply consolidated Terraform stack"
	@echo "  tf-destroy    Destroy consolidated Terraform stack"
	@echo "  test          Run Terraform validation, Bash syntax checks, and Maven tests"
	@echo "  burn-rebuild  Execute full destroy and rebuild disaster recovery script"

up:
	docker compose -f $(COMPOSE_FILE) up -d --wait

down:
	docker compose -f $(COMPOSE_FILE) down -v

health:
	curl -fsS $(LOCALSTACK_HEALTH_URL) | jq .

tf-init:
	terraform -chdir=$(TF_DIR) init

tf-apply:
	terraform -chdir=$(TF_DIR) apply -auto-approve

tf-destroy:
	terraform -chdir=$(TF_DIR) destroy -auto-approve

test:
	terraform -chdir=$(TF_DIR) fmt -check -recursive
	terraform -chdir=$(TF_DIR) init -backend=false
	terraform -chdir=$(TF_DIR) validate
	@if compgen -G "scripts/*.sh" > /dev/null; then bash -n scripts/*.sh; fi
	@if [ -f "$(BACKEND_POM)" ]; then mvn -f $(BACKEND_POM) test; fi

burn-rebuild:
	./scripts/burn-and-rebuild.sh
