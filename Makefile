# Local build and test for the custom Debezium PostgreSQL connector.
# Everything runs in Docker (see docker-compose.yml); no local JDK or Maven needed.

COMPOSE ?= docker compose
MVN_RUN  = $(COMPOSE) --profile tools run --rm maven mvn -B -ntp

.PHONY: help up build test down clean logs

help:
	@echo "Targets:"
	@echo "  make up     Start PostgreSQL (waits until healthy)"
	@echo "  make build  Compile, package the plugin ZIP into ./plugin"
	@echo "  make test   Run unit + PostgreSQL integration tests and print results"
	@echo "  make down   Stop containers"
	@echo "  make clean  Stop containers, delete the Postgres volume and target/"
	@echo "  make logs   Tail PostgreSQL logs"

up:
	$(COMPOSE) up -d --wait postgres

build:
	$(MVN_RUN) clean package

test: up
	$(MVN_RUN) test -Dsurefire.useFile=false

down:
	$(COMPOSE) down

clean:
	$(COMPOSE) down -v
	rm -rf custom_module/target

logs:
	$(COMPOSE) logs -f postgres
