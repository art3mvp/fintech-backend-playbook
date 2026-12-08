# Snippets: feature flags and experiments (Java 21)

Back to [the main README](../README.md#17-feature-flags-and-experiments).

| File | Shows |
|---|---|
| `flags/FeatureFlags.java` | A port we own; business code never imports a vendor SDK |
| `flags/FlagKey.java` | Every release flag declared with an owner and a removal date |
| `flags/FlagContext.java` | Minimal targeting data (no personal data sent to the flag provider) |
| `flags/OpenFeatureFlags.java`, `FeatureFlagConfig.java` | Adapter to the OpenFeature SDK with a safe default |
| `order/recurring/RecurringPlanService.java` | The new recurring-plan flow behind the flag: one decision point per entry, kill switch on execution, idempotent execution (claim row + idempotency key) |
| `experiment/ExperimentAssignment.java` | Deterministic, stateless variant assignment by hashing (experiment key + account id) |
| `experiment/ExperimentMetrics.java` | Exposure/conversion counters with bounded tags (for SRM detection and dashboards, not for the final analysis) |
| `experiment/FundingPromptExperiment.java` | Using both in an experiment |
| `../src/test/.../ExperimentAssignmentTest.java` | Stability and split checks |

## Wiring a provider

OpenFeature is an API; the actual flag service is plugged in as a *provider*. At application startup:

```java
// e.g. in an ApplicationRunner or @PostConstruct of a config class
OpenFeatureAPI.getInstance().setProviderAndWait(provider); // provider for your flag service, or InMemoryProvider in tests
```

`setProviderAndWait` blocks until the provider is ready, so the first evaluations do not silently fall back
to defaults during startup. If it fails, the service still starts and every flag returns its default (OFF).

## Verification note

The pure-JDK parts (`Experiment`, `ExperimentAssignment`) and the test logic were compiled and run with
JDK 21. The Spring/Micrometer/OpenFeature parts were compiled against minimal stubs of the APIs used
(signatures taken from the official OpenFeature Java docs and standard Micrometer/Spring usage), because
Maven Central was not reachable from the authoring environment; run `mvn verify` once before relying on it.
