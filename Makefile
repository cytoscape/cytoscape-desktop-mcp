.PHONY: clean test integration-test cytoscape-api build lint lint-fix coverage install install-release publish-app updateversion build_claude_mcpb \
        check-bridge-version stage-npm-bridge publish-npm-bridge stamp-server-json publish-registry help
.DEFAULT_GOAL := help

GRADLEW := ./gradlew

# --- Cytoscape 3.11 API ---------------------------------------------------------
# Built from source until 3.11 is published to the Cytoscape Maven repository.
#
# Pinned to commits of each `develop` branch, because CI and the release job run these builds.
# To bump: copy the newest commit of each branch, then run both test suites.
# To try a branch locally: make cytoscape-api CYTOSCAPE_BRANCH=develop
CYTOSCAPE_PARENT_COMMIT := 603c8d7ff1f93bce5add908909dea88766470eda
CYTOSCAPE_API_COMMIT    := ee34605ff49807efb1fd88beac1177e103c03dcc
CYTOSCAPE_BRANCH        ?=
CYTOSCAPE_SRC           := build/cytoscape-src

# $(call checkout,repository,commit,folder)
checkout = git init -q $(3) && \
	git -C $(3) fetch -q --depth 1 https://github.com/cytoscape/$(1).git $(or $(CYTOSCAPE_BRANCH),$(2)) && \
	git -C $(3) checkout -q FETCH_HEAD

# $(call maven_install,folder) — tries three times, so one failed download does not end the build.
maven_install = cd $(1) && for attempt in 1 2 3; do \
	mvn -B -q -DskipTests -Dmaven.javadoc.skip=true install && exit 0; \
	echo "Maven attempt $$attempt of 3 failed in $(1)"; sleep 5; \
	done; exit 1

# --- MCPB bridge / MCP Registry ------------------------------------------------
# The bridge is a separate component from the app JAR, released on its own tags
# (mcpb-vX.Y.Z). claude-extension/manifest.json's `version` is the source of
# truth for the bridge and is NEVER stamped at build time — it intentionally
# diverges from the JAR version.
NPM_PKG         := @cytoscape/cytoscape-desktop-mcp-bridge
SERVER_NAME     := io.github.cytoscape/cytoscape-desktop-mcp-bridge
BRIDGE_MANIFEST := claude-extension/manifest.json
BRIDGE_PREFIX   := mcpb-v
MCPB            := build/cytoscape-mcp.mcpb
SERVER_JSON     := registry/server.json
STAMPED         := build/server.json
PUBLISHER       := .tools/mcp-publisher
REPO_URL        := https://github.com/cytoscape/cytoscape-desktop-mcp
REGISTRY        := https://registry.modelcontextprotocol.io

# Pinned release of the third-party mcp-publisher CLI (from
# modelcontextprotocol/registry) that uploads our registry metadata. This is that
# tool's own version — unrelated to the bridge version in $(BRIDGE_MANIFEST).
#
# The tarball is verified against a pinned sha256 before extraction, because it is
# executed in the release job while it holds OIDC publish rights to npm and the
# MCP Registry.
# To bump: change the version, then refresh all four hashes from
#   https://github.com/modelcontextprotocol/registry/releases/download/<VER>/registry_<VER#v>_checksums.txt
# An unlisted platform is a hard error rather than an unverified download.
MCP_PUBLISHER_CLI_VERSION := v1.8.0
MCP_PUBLISHER_BASE        := https://github.com/modelcontextprotocol/registry/releases/download/$(MCP_PUBLISHER_CLI_VERSION)
MCP_PUBLISHER_SHA256_linux_amd64  := 1370446bbe74d562608e8005a6ccce02d146a661fbd78674e11cc70b9618d6cf
MCP_PUBLISHER_SHA256_linux_arm64  := c978982c60e1b4903a976de090f04dc4fac4a320daa50704fcad2dbc93433d62
MCP_PUBLISHER_SHA256_darwin_amd64 := 5350f756e8408d0e22802b7f384af941448358b503eb1e1772979a61b9b99fde
MCP_PUBLISHER_SHA256_darwin_arm64 := e74f8846c3b5d0428cfeae3f9f520bbf9031d18e68224108c3760d60b6aaf2e0

# Set by GitHub Actions on a `release` event. Overridable for local dry runs.
TAG             ?= $(GITHUB_REF_NAME)

help:
	@echo "Usage: make [target]"
	@echo ""
	@echo "Targets:"
	@echo "  clean            run gradle clean"
	@echo "  test             run tests with gradle test"
	@echo "  integration-test run the built app JAR inside Karaf and test it over HTTP"
	@echo "  cytoscape-api    build the Cytoscape 3.11 API into the local Maven repository (needed once)"
	@echo "  build            build the OSGi bundle JAR"
	@echo "  lint             check code formatting with Spotless"
	@echo "  lint-fix         auto-fix Spotless formatting"
	@echo "  coverage         run tests and generate JaCoCo report (build/reports/jacoco/test/html/index.html)"
	@echo "  install          install to local Maven repository"
	@echo "  install-release  build release JAR with VERSION (e.g. make install-release VERSION=1.2.3)"
	@echo "  publish-app      publish the VERSION app JAR to the NRNB Nexus (run install-release first)"
	@echo "  updateversion    update project version in build.gradle"
	@echo "  build_claude_mcpb  package claude-extension/ into build/cytoscape-mcp.mcpb"
	@echo ""
	@echo "MCPB bridge / MCP Registry (bridge version comes from $(BRIDGE_MANIFEST)):"
	@echo "  check-bridge-version  assert TAG ($(BRIDGE_PREFIX)X.Y.Z) matches the bridge manifest version"
	@echo "  stage-npm-bridge      stage the npm package in build/npm-staging (no publish)"
	@echo "  stamp-server-json     write build/server.json from $(SERVER_JSON) (no publish)"
	@echo "  publish-npm-bridge    publish $(NPM_PKG) to npm if that version is absent"
	@echo "  publish-registry      publish to the MCP Registry if that version is absent"

clean:
	$(GRADLEW) clean

test:
	$(GRADLEW) test

# The unit tests have their own target, so this one skips them.
# VERSION is optional and tests the release JAR of that version.
integration-test:
	$(GRADLEW) integrationTest -x test $(if $(VERSION),-PreleaseVersion=$(VERSION))

# event-api goes first: the API's own build looks it up in the local repository.
cytoscape-api:
	rm -rf $(CYTOSCAPE_SRC)
	mkdir -p $(CYTOSCAPE_SRC)
	$(call checkout,cytoscape-parent,$(CYTOSCAPE_PARENT_COMMIT),$(CYTOSCAPE_SRC)/parent)
	$(call checkout,cytoscape-api,$(CYTOSCAPE_API_COMMIT),$(CYTOSCAPE_SRC)/api)
	$(call maven_install,$(CYTOSCAPE_SRC)/parent)
	$(call maven_install,$(CYTOSCAPE_SRC)/api/event-api)
	$(call maven_install,$(CYTOSCAPE_SRC)/api)

lint:
	$(GRADLEW) spotlessCheck

lint-fix:
	$(GRADLEW) spotlessApply

coverage:
	$(GRADLEW) jacocoTestReport

build: clean
	$(GRADLEW) jar

install: clean
	$(GRADLEW) publishToMavenLocal

install-release:
	@if [ -z "$(VERSION)" ]; then echo "Error: VERSION is required. Usage: make install-release VERSION=1.2.3"; exit 1; fi
	$(GRADLEW) clean jar -PreleaseVersion=$(VERSION)

# Skips the unit tests, which install-release already ran on this JAR.
publish-app:
	@if [ -z "$(VERSION)" ]; then echo "Error: VERSION is required. Usage: make publish-app VERSION=1.2.3"; exit 1; fi
	$(GRADLEW) publish -x test -PreleaseVersion=$(VERSION)

updateversion:
	@echo "Edit the 'version' property in build.gradle directly."

# manifest.json is copied verbatim — the bridge version is hand-maintained there.
# The zip is made reproducible so an unchanged bridge always yields the same
# sha256: mtimes normalized (zip embeds them), -X drops platform attributes, and
# the entry list is sorted (plain `zip -r` follows unstable readdir order).
build_claude_mcpb:
	rm -rf build/mcpb-staging build/cytoscape-mcp.mcpb
	mkdir -p build/mcpb-staging
	cp claude-extension/manifest.json build/mcpb-staging/manifest.json
	cp claude-extension/icon.png build/mcpb-staging/icon.png
	cp -r claude-extension/server build/mcpb-staging/server
	rm -f build/mcpb-staging/server/package.json build/mcpb-staging/server/README.md
	find build/mcpb-staging -exec touch -t 200001010000 {} +
	cd build/mcpb-staging && find . -type f | LC_ALL=C sort | zip -qX ../cytoscape-mcp.mcpb -@
	@echo "Built build/cytoscape-mcp.mcpb"

check-bridge-version:
	@command -v jq >/dev/null || { echo "Error: jq required for publishing (brew install jq)"; exit 1; }
	@if [ -z "$(TAG)" ]; then \
	  echo "Error: TAG is empty (GITHUB_REF_NAME unset). Pass TAG=$(BRIDGE_PREFIX)X.Y.Z"; exit 1; fi
	@case "$(TAG)" in $(BRIDGE_PREFIX)*) ;; \
	  *) echo "Error: '$(TAG)' is not a bridge tag (expected $(BRIDGE_PREFIX)X.Y.Z)"; exit 1;; esac
	@TAG_VER="$(TAG:$(BRIDGE_PREFIX)%=%)"; MAN_VER=$$(jq -r .version $(BRIDGE_MANIFEST)); \
	if [ "$$TAG_VER" != "$$MAN_VER" ]; then \
	  echo "Error: tag says $$TAG_VER but $(BRIDGE_MANIFEST) says $$MAN_VER"; exit 1; \
	fi; \
	echo "bridge version $$MAN_VER"

$(PUBLISHER):
	@mkdir -p .tools
	@OS=$$(uname -s | tr '[:upper:]' '[:lower:]'); \
	ARCH=$$(uname -m | sed 's/x86_64/amd64/;s/aarch64/arm64/'); \
	PLAT="$${OS}_$${ARCH}"; \
	case "$$PLAT" in \
	  linux_amd64)  EXPECTED="$(MCP_PUBLISHER_SHA256_linux_amd64)"  ;; \
	  linux_arm64)  EXPECTED="$(MCP_PUBLISHER_SHA256_linux_arm64)"  ;; \
	  darwin_amd64) EXPECTED="$(MCP_PUBLISHER_SHA256_darwin_amd64)" ;; \
	  darwin_arm64) EXPECTED="$(MCP_PUBLISHER_SHA256_darwin_arm64)" ;; \
	  *) echo "Error: no pinned sha256 for platform '$$PLAT'."; \
	     echo "  Add MCP_PUBLISHER_SHA256_$$PLAT to the Makefile from upstream's checksums.txt."; \
	     exit 1 ;; \
	esac; \
	TGZ=".tools/mcp-publisher_$$PLAT.tar.gz"; \
	curl --proto '=https' --tlsv1.2 -fsSL \
	  "$(MCP_PUBLISHER_BASE)/mcp-publisher_$$PLAT.tar.gz" -o "$$TGZ"; \
	ACTUAL=$$(openssl dgst -sha256 -r "$$TGZ" | cut -d' ' -f1); \
	if [ "$$ACTUAL" != "$$EXPECTED" ]; then \
	  echo "Error: sha256 mismatch for mcp-publisher_$$PLAT.tar.gz ($(MCP_PUBLISHER_CLI_VERSION))"; \
	  echo "  expected $$EXPECTED"; \
	  echo "  actual   $$ACTUAL"; \
	  rm -f "$$TGZ"; exit 1; \
	fi; \
	tar xz -C .tools -f "$$TGZ" mcp-publisher; \
	rm -f "$$TGZ"; \
	echo "verified mcp-publisher_$$PLAT.tar.gz sha256"
	@$(PUBLISHER) --version

# Staging and stamping are separate targets so they can be inspected without
# invoking anything that could actually publish.
stage-npm-bridge: check-bridge-version
	@BRIDGE_VER=$$(jq -r .version $(BRIDGE_MANIFEST)); \
	rm -rf build/npm-staging && mkdir -p build/npm-staging; \
	cp claude-extension/server/index.js build/npm-staging/index.js; \
	cp claude-extension/server/README.md build/npm-staging/README.md; \
	jq --arg v "$$BRIDGE_VER" '.version = $$v' claude-extension/server/package.json \
	  > build/npm-staging/package.json; \
	echo "staged $(NPM_PKG)@$$BRIDGE_VER in build/npm-staging"

publish-npm-bridge: stage-npm-bridge
	@BRIDGE_VER=$$(jq -r .version build/npm-staging/package.json); \
	if npm view "$(NPM_PKG)@$$BRIDGE_VER" version >/dev/null 2>&1; then \
	  echo "bridge $$BRIDGE_VER already on npm, skipping"; \
	else \
	  npm publish ./build/npm-staging --access public; \
	fi

stamp-server-json: check-bridge-version
	@if [ ! -f $(MCPB) ]; then \
	  echo "Error: $(MCPB) not found. Run 'make build_claude_mcpb' first"; exit 1; fi
	@BRIDGE_VER=$$(jq -r .version $(BRIDGE_MANIFEST)); \
	SHA=$$(openssl dgst -sha256 -r $(MCPB) | cut -d' ' -f1); \
	jq --arg v "$$BRIDGE_VER" \
	   --arg url "$(REPO_URL)/releases/download/$(TAG)/cytoscape-mcp.mcpb" \
	   --arg sha "$$SHA" \
	   '.version = $$v | (.packages[] | select(.registryType == "mcpb")) |= (.identifier = $$url | .fileSha256 = $$sha) | (.packages[] | select(.registryType == "npm")).version = $$v' \
	   $(SERVER_JSON) > $(STAMPED); \
	LEFT=$$(grep -o '__[A-Z0-9_]*__' $(STAMPED) | sort -u | tr '\n' ' '); \
	if [ -n "$$LEFT" ]; then \
	  echo "Error: unsubstituted tokens in $(STAMPED): $$LEFT"; \
	  echo "  (a jq path in stamp-server-json no longer matches $(SERVER_JSON))"; exit 1; \
	fi; \
	echo "stamped $(STAMPED) for $$BRIDGE_VER"

# Both publishes authenticate with the job's GitHub OIDC identity: npm via
# trusted publishing, the registry via `login github-oidc`.
publish-registry: $(PUBLISHER) publish-npm-bridge stamp-server-json
	@BRIDGE_VER=$$(jq -r .version $(BRIDGE_MANIFEST)); \
	if curl -sf "$(REGISTRY)/v0.1/servers?search=$(SERVER_NAME)" \
	     | jq -e --arg n "$(SERVER_NAME)" --arg v "$$BRIDGE_VER" \
	         '[.servers[] | (.server // .) | select(.name == $$n and .version == $$v)] | length > 0' >/dev/null; then \
	  echo "$(SERVER_NAME) $$BRIDGE_VER already in registry, skipping publish"; \
	else \
	  if [ -n "$$ACTIONS_ID_TOKEN_REQUEST_URL" ]; then AUTH=github-oidc; else AUTH=github; fi; \
	  echo "authenticating with $$AUTH"; \
	  $(PUBLISHER) login $$AUTH && \
	  $(PUBLISHER) validate $(STAMPED) && \
	  $(PUBLISHER) publish $(STAMPED); \
	fi
