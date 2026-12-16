# Action tracker

| Step | Owner | Status | Evidence / next result |
|---|---|---|---|
| Consolidate business rules | Assistant from Saquib's decisions | Complete | specification.md |
| Document states and trade-offs | Assistant | Complete | specification.md and architecture-decisions.md |
| Build local payment and provider simulation | Assistant | Complete | Application source and demo API |
| Add stock holds, recovery jobs and outbox | Assistant | Complete | Database schema and workers |
| Add failure and concurrency tests | Assistant | Complete on H2 | 19 scenarios passed; validation.md |
| Package source and local instructions | Assistant | Complete | Source, Maven wrapper, self-building start scripts and documentation |
| Review behaviour and implementation choices | Saquib + assistant | Next | Walk through timeout-after-charge demo |
| Verify on PostgreSQL | Assistant | Complete for the test suite | 19 scenarios passed on PostgreSQL 16, 16 Dec 2026; restart drill not run on PostgreSQL |
| Prove actual process restart recovery | Assistant | Complete on H2 | Forced process kill after provider commit; recovered after restart |
| Add CI, migrations and dependency review | Assistant | Pending | Reproducible build pipeline |
| Design AWS networking and deployment | Saquib + assistant | Later | Course prerequisites, account and budget |
| Implement authentication and real provider boundary | Saquib + assistant | Later | Security and provider contract |
| Publish portfolio repository | Saquib + assistant | Complete | Public GitHub repository, December 2026 |

## Saquib's next local actions

1. Download and extract the project.
2. For the first demo, run `start-demo.cmd` (Windows) with a Java 17+ JDK installed. It builds the app on first run.
3. For source review, open it as a Maven project in IntelliJ with a Java 17+ JDK. Run `mvnw.cmd test`.
4. Open http://localhost:8080 and demonstrate a charge followed by timeout.
5. Review the prototype assumptions with the assistant before expanding scope.

No AWS account or cloud spend is required for these steps.
