COMPOSE := docker compose -f deploy/docker-compose.yml

.PHONY: build up down smoke test system-test logs

## Build every jar (no tests).
build:
	mvn -B -ntp -DskipTests package

## Build, then start the whole stack: infrastructure, simulators, services, Grafana.
up: build
	$(COMPOSE) up -d --build

down:
	$(COMPOSE) down -v

## Buy 1 g of gold through the running stack and check the trace (needs curl and jq).
smoke:
	deploy/smoke.sh

## Every unit and integration test (Docker required for Testcontainers).
test:
	mvn -B -ntp verify

## Whole stack with Toxiproxy, injected faults and invariant checks (starts and stops its own stack).
system-test: build
	mvn -B -ntp -Psystem-tests -pl system-tests verify

logs:
	$(COMPOSE) logs -f --tail=100
