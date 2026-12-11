# Metrics

OpenLoadFlow fills the metrics of the load flow result (`LoadFlowResult.getMetrics()`) and of each component result
(`LoadFlowResult.ComponentResult.getMetrics()`). Keys are defined in `com.powsybl.openloadflow.OpenLoadFlowMetrics`.
Values are strings; times are wall-clock times in milliseconds, with a microsecond resolution (e.g. `12.345`).

## Global metrics

| Key                       | Description          |
|---------------------------|----------------------|
| `na.olf.global.totalTime` | Whole load flow run. |

## Component metrics

The engine runs once per connected component. When a connected component contains several synchronous components
(AC-DC networks), each component result of that connected component carries the same metrics.

Component metrics are empty when the engine did not run for the component: component not calculated, or result reused
from the [network cache](parameters.md#networkcacheenabled) because nothing changed since the previous run.

| Key                                            | AC | DC | Description                                                                                                                          |
|------------------------------------------------|----|----|--------------------------------------------------------------------------------------------------------------------------------------|
| `na.olf.component.solverType`                  | ✓  |    | AC solver: `NEWTON_RAPHSON`, `FAST_DECOUPLED` or `NEWTON_KRYLOV`.                                                                   |
| `na.olf.component.solverStatus`                | ✓  |    | Status of the last solver run: `CONVERGED`, `MAX_ITERATION_REACHED`, `SOLVER_FAILED`, `UNREALISTIC_STATE` or `NO_CALCULATION`.     |
| `na.olf.component.initialMismatchNorm`         | ✓  |    | L2 norm of the per-unit equation mismatches before the first iteration of the first solver run. Not available with `NEWTON_KRYLOV`. |
| `na.olf.component.finalMismatchNorm`           | ✓  |    | L2 norm of the per-unit equation mismatches after the last iteration of the last solver run. Not available with `NEWTON_KRYLOV`.    |
| `na.olf.component.engineTime`                  | ✓  | ✓  | Whole engine run.                                                                                                                    |
| `na.olf.component.voltageInitTime`             | ✓  |    | Preparation of the voltage initializer, e.g. a DC load flow when `voltageInitMode` is `DC_VALUES`.                                  |
| `na.olf.component.solverTime`                  | ✓  | ✓  | All solver runs: the initial run and the re-runs triggered by outer loops.                                                          |
| `na.olf.component.outerLoop.iterations`        | ✓  | ✓  | Total number of outer loop iterations.                                                                                               |
| `na.olf.component.outerLoop.lastUnstable`      | ✓  | ✓  | Name of the last outer loop that modified the equation system. Absent if none did.                                                  |
| `na.olf.component.outerLoop.<name>.iterations` | ✓  | ✓  | Number of times the outer loop modified the equation system and triggered a new solver run.                                         |
| `na.olf.component.outerLoop.<name>.checkTime`  | ✓  | ✓  | Time spent checking the outer loop status and modifying the equation system.                                                        |
| `na.olf.component.outerLoop.<name>.solverTime` | ✓  | ✓  | Time of the solver re-runs triggered by the outer loop.                                                                             |

`<name>` is the outer loop name, as used in the [outerLoopNames](parameters.md#outerloopnames) parameter
(e.g. `DistributedSlack`, `ReactiveLimits`). Every outer loop active for the component is reported, including those
with 0 iterations.

The initial solver run time is `solverTime` minus the sum of the outer loops `solverTime`.
