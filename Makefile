# Local build, test, and demo for the custom Debezium PostgreSQL connector.
# Everything runs in Docker (see docker-compose.yml); no local JDK or Maven needed.

COMPOSE ?= docker compose
MVN_RUN  = $(COMPOSE) --profile tools run --rm maven mvn -B -ntp
PLUGIN_ZIP = $(firstword $(wildcard plugin/*.zip))
PLUGIN_DIR = build/connect-plugins/custom-debezium-postgres

.PHONY: help up stack-up build plugin test unit-test e2e demo events down clean logs

help:
	@echo "Targets:"
	@echo "  make up         Start PostgreSQL only"
	@echo "  make stack-up   Start PostgreSQL, Kafka and Kafka Connect (with the plugin)"
	@echo "  make build      Compile, package the plugin ZIP into ./plugin"
	@echo "  make test       Unit + PostgreSQL integration tests, then end-to-end Kafka check"
	@echo "  make e2e        Start the stack, register the connector, verify events reach Kafka"
	@echo "  make demo       Run e2e, then keep a consumer running; events print in its logs"
	@echo "  make events     Follow the events consumer logs (run 'make demo' first)"
	@echo "  make down       Stop containers"
	@echo "  make clean      Stop containers, delete volumes, target/ and build/"
	@echo "  make logs       Tail PostgreSQL, Kafka and Connect logs"

up:
	$(COMPOSE) up -d --wait postgres

stack-up:
	$(COMPOSE) up -d --wait postgres kafka connect

build:
	$(MVN_RUN) clean package

# Expand the built plugin ZIP into a flat directory Kafka Connect can load.
plugin: $(PLUGIN_ZIP)
	@test -n "$(PLUGIN_ZIP)" || { echo "No plugin ZIP in plugin/. Run 'make build' first."; exit 1; }
	rm -rf $(PLUGIN_DIR)
	mkdir -p $(PLUGIN_DIR)
	unzip -q -o -j $(PLUGIN_ZIP) '*.jar' -d $(PLUGIN_DIR)
	# The Glue schema-registry converter bundles an older AWS SDK core that clashes with
	# the connector's SDK (NoSuchFieldError on SdkSystemSetting). The local environment
	# uses JSON converters, so it is not needed here.
	rm -f $(PLUGIN_DIR)/schema-registry-kafkaconnect-converter-*.jar

unit-test: up
	$(MVN_RUN) test -Dsurefire.useFile=false

e2e: plugin stack-up
	bash scripts/e2e.sh

test: unit-test e2e

demo: e2e
	$(COMPOSE) --profile demo up -d events
	@echo "Events are printed by the 'events' service. Follow them with: make events"

events:
	$(COMPOSE) logs -f events

down:
	$(COMPOSE) --profile demo --profile tools down

clean:
	$(COMPOSE) --profile demo --profile tools down -v
	rm -rf custom_module/target build

logs:
	$(COMPOSE) logs -f postgres kafka connect
