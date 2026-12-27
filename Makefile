JAVAC = javac
JAVA = java
JAR = jar
MAIN_SOURCES := $(wildcard src/main/java/music/*.java)
TEST_SOURCES := $(wildcard src/test/java/music/*Test.java)
BENCHMARK_SOURCES := $(wildcard benchmarks/*.java)
TEST_CLASSES := $(patsubst src/test/java/music/%.java,music.%,$(TEST_SOURCES))
ifeq ($(origin REVISION), undefined)
REVISION := $(shell sh scripts/source-revision.sh)
endif
export REVISION
ARTIFACT := build/music-recommender.jar

.PHONY: build test clean

build:
	@test -n "$$REVISION" || { echo "REVISION is empty. Unset it for automatic detection or supply a revision." >&2; exit 1; }
	mkdir -p build
	rm -rf build/classes
	mkdir -p build/classes
	$(JAVAC) --release 17 -encoding UTF-8 -d build/classes $(MAIN_SOURCES)
	printf 'Implementation-Version: %s\n' "$$REVISION" > build/manifest.mf
	$(JAR) --create --date=2000-01-01T00:00:00Z --manifest build/manifest.mf --file $(ARTIFACT) --main-class music.Main -C build/classes .

# Python integration checks use assert for their pass/fail conditions.
test: private override export PYTHONOPTIMIZE := 0
test: build
	rm -rf build/benchmark-classes
	mkdir -p build/benchmark-classes
	$(JAVAC) --release 17 -encoding UTF-8 -cp $(ARTIFACT) -d build/benchmark-classes $(BENCHMARK_SOURCES)
	rm -rf build/test-classes
	mkdir -p build/test-classes
	$(JAVAC) --release 17 -encoding UTF-8 -cp build/classes -d build/test-classes $(TEST_SOURCES)
	@set -e; for test in $(TEST_CLASSES); do \
		echo "Running $$test"; \
		$(JAVA) -cp build/classes:build/test-classes $$test; \
	done
	@set -eu; dir=$$(mktemp -d); trap 'rmdir "$$dir"' EXIT; \
		version=$$(cd "$$dir" && "$(JAVA)" -jar "$(abspath $(ARTIFACT))" --version); \
		test "$$version" = "$$REVISION"
	@python3 src/test/sh/recommend-listener.py "$(JAVA)" "$(ARTIFACT)"
	@$(JAVA) -jar $(ARTIFACT) evaluate --limit 3 > /dev/null
	@python3 src/test/sh/validate-dataset.py "$(JAVA)" "$(ARTIFACT)"
	@python3 src/test/sh/report-encoding.py "$(JAVA)" "$(ARTIFACT)"
	@python3 src/test/sh/compare-reports.py
	@python3 src/test/sh/evaluation-json.py "$(JAVA)" "$(ARTIFACT)"
	@python3 src/test/sh/feedback-large.py "$(JAVA)" "$(ARTIFACT)"
	@python3 src/test/sh/feedback-restart.py "$(JAVA)" "$(ARTIFACT)"
	@python3 src/test/sh/http-shutdown.py "$(JAVA)" "$(ARTIFACT)"
	@bash src/test/sh/feedback-write-failure.sh "$(JAVA)" "$(ARTIFACT)"
	@python3 src/test/sh/readiness-status.py
	@bash src/test/sh/packaged-readiness.sh "$(JAVA)" "$(ARTIFACT)"
	@set -eu; if message=$$(bash src/test/sh/packaged-readiness.sh "$(JAVA)" "$(ARTIFACT)" "" 2>&1); then \
		echo "Readiness check accepted an empty expected revision" >&2; exit 1; \
	fi; test "$$message" = "Expected revision must not be empty"
	@bash src/test/sh/reproducible-jar.sh "$(MAKE)" "$(JAVAC)" "$(JAR)" "$(ARTIFACT)"
	@if command -v git >/dev/null; then bash src/test/sh/source-revision.sh; fi

clean:
	rm -rf build
