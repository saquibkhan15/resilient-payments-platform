# Action tracker

| Step | Owner | Status | Evidence / next result |
|---|---|---|---|
| Consolidate business rules | Assistant from Saquib's decisions | Complete | specification.md |
| Document states and trade-offs | Assistant | Complete | specification.md and architecture-decisions.md |
| Build local payment and provider simulation | Assistant | Complete | Application source and demo API |
| Add stock holds, recovery jobs and outbox | Assistant | Complete | Database schema and workers |
| Add failure and concurrency tests | Assistant | Complete on H2 | 19 scenarios passed; validation.md |
| Package source and local instructions | Assistant | Complete | Source, prebuilt JAR and documentation archive |
| Review behaviour and implementation choices | Saquib + assistant | Next | Walk through timeout-after-charge demo |
| Verify on PostgreSQL | Assistant / local environment | Pending | Same test suite on a disposable PostgreSQL database |
| Prove actual process restart recovery | Assistant | Complete on H2 | Forced process kill after provider commit; recovered after restart |
| Add CI, migrations and dependency review | Assistant | Pending | Reproducible build pipeline |
| Design AWS networking and deployment | Saquib + assistant | Later | Course prerequisites, account and budget |
| Implement authentication and real provider boundary | Saquib + assistant | Later | Security and provider contract |
| Publish portfolio repository | Saquib + assistant | Later | Reviewed, validated public release |

## Saquib's next local actions

1. Download and extract the project.
2. For the first demo, run `java -jar runnable/resilient-payments-0.1.0.jar` using Java 17+.
3. For source review, open it as a Maven project in IntelliJ with a Java 17+ JDK. Run `mvn test`.
4. Open http://localhost:8080 and demonstrate a charge followed by timeout.
5. Review the prototype assumptions with the assistant before expanding scope.

No AWS account or cloud spend is required for these steps.
