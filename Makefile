SHELL := /bin/bash
COMPOSE := docker compose -f local-test/docker-compose.yml
PLUGIN_DIR := local-test/plugins/custom-debezium-postgres
RESULTS := local-test/results

.PHONY: help build up register test logs down clean

help:
	@echo "make test      build plugin, start Postgres 18 + Kafka + Connect + LocalStack, run tests, write $(RESULTS)/"
	@echo "make build     mvn package and unpack plugin into $(PLUGIN_DIR)"
	@echo "make up        start the docker compose stack"
	@echo "make register  (re)register the connector"
	@echo "make logs      follow Kafka Connect logs"
	@echo "make down      stop the stack and remove volumes"
	@echo "make clean     down + remove results and unpacked plugin"

build:
	mvn -f custom_module/pom.xml clean package -DskipTests -B
	rm -rf $(PLUGIN_DIR) && mkdir -p $(PLUGIN_DIR)
	unzip -q -o plugin/custom-debezium-postgres-connector-plugin-*.zip -d $(PLUGIN_DIR)

up:
	@local-test/gen-certs.sh
	@test -d $(PLUGIN_DIR) || { echo "plugin not built: run 'make build' first"; exit 1; }
	$(COMPOSE) up -d --wait

register:
	curl -s -X DELETE http://localhost:8083/connectors/localtest-postgres || true
	curl -s -X POST -H 'Content-Type: application/json' --data @local-test/connector.json http://localhost:8083/connectors

test: build
	@mkdir -p $(RESULTS)
	@$(COMPOSE) down -v >/dev/null 2>&1 || true
	@$(MAKE) --no-print-directory up
	@set -o pipefail; bash local-test/tests/run_tests.sh 2>&1 | tee $(RESULTS)/test-run.log

logs:
	$(COMPOSE) logs -f connect

down:
	$(COMPOSE) down -v

clean: down
	rm -rf $(RESULTS) local-test/plugins local-test/certs
