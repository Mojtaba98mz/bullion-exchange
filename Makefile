COMPOSE := docker compose -f deploy/docker-compose.yml

.PHONY: build up down smoke test logs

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

logs:
	$(COMPOSE) logs -f --tail=100
