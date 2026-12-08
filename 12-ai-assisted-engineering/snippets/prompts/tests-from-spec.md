# Tests from a specification

Write tests for `<fully.qualified.ClassName>` **from the specification below, not from the implementation**.
Use the implementation only to find signatures.

**Specification**:
<paste the rules, formulas, state transitions; include units, rounding, currencies>

**Cases to cover**: happy path; each boundary (<list>); invalid inputs (<list>); <currency/time/zero cases>;
<for shared state or consumers: concurrency and redelivery as *IT.java with Testcontainers>.

**Style**: JUnit 5 + AssertJ; `@ParameterizedTest` + `@CsvSource` for tables; `isEqualByComparingTo` for money;
assert outcomes, not only mock interactions; synthetic data only.

**Run**: `./mvnw test -Dtest=<TestClass>` then
`./mvnw org.pitest:pitest-maven:mutationCoverage -DtargetClasses=<package>.*` and list surviving mutants.

**Important**: if a test fails because the implementation disagrees with the specification,
do NOT change the test. Stop and report: spec line, expected, actual.
