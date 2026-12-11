# Metrics

OpenLoadFlow fills the metrics of the load flow result (`LoadFlowResult.getMetrics()`) and of each component result
(`LoadFlowResult.ComponentResult.getMetrics()`). All keys start with `na.olf.global.` or `na.olf.component.`.
Their constants are defined in `com.powsybl.openloadflow.OpenLoadFlowMetrics`.

Values are strings. Times are wall-clock times in milliseconds, with a microsecond resolution (e.g. `12.345`).

Metrics are only filled by the load flow. Security analysis and sensitivity analysis results are not affected.

## Global metrics

The load flow run is split in successive, non-overlapping phases. `totalTime` is exactly the sum of the four phase times.

| Key                                 | Description                                                                                                                                                                                     |
|-------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `na.olf.global.networkLoadingTime`  | Building the LfNetwork of every component from the IIDM network. With the [network cache](parameters.md#networkcacheenabled), it also includes the creation of the component contexts, and is close to 0 when LfNetworks are taken from the cache. |
| `na.olf.global.engineTime`          | Running the load flow engine on every component, including the creation and closing of each component's context when the network cache is not used. See `na.olf.component.engineTime`. |
| `na.olf.global.networkUpdateTime`   | Writing the results back to the IIDM network: state reset, slack and reference terminals, voltages, flows, regulation states, and flows of zero or low impedance branches.                  |
| `na.olf.global.otherTime`           | Everything else: reading and logging parameters, creating the AC or DC parameters, cleaning up temporary variants, building the result. Computed as `totalTime` minus the three times above. |
| `na.olf.global.totalTime`           | Whole load flow run.                                                                                                                                                                            |
| `na.olf.global.networkCacheUsed`    | `true` if the LfNetworks were taken from the network cache instead of being built.                                                                                                             |

## Component metrics

The engine runs once per connected component. When a connected component contains several synchronous components
(AC-DC networks), each component result of that connected component carries the same metrics.

Component metrics are empty when the engine did not run for the component: component not calculated
(`NO_CALCULATION` status) or, with the network cache, result reused because nothing changed since the previous run.

| Key                                                 | AC | DC | Description                                                                                                                                                                                       |
|-----------------------------------------------------|----|----|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `na.olf.component.solverType`                       | ✓  |    | AC solver: `NEWTON_RAPHSON`, `FAST_DECOUPLED` or `NEWTON_KRYLOV`.                                                                                                                                |
| `na.olf.component.solverStatus`                     | ✓  |    | Status of the last solver run: `CONVERGED`, `MAX_ITERATION_REACHED`, `SOLVER_FAILED`, `UNREALISTIC_STATE` or `NO_CALCULATION`. More detailed than the component status.                        |
| `na.olf.component.initialMismatchNorm`              | ✓  |    | L2 norm of the per-unit equation mismatches before the first iteration of the first solver run. Not available with `NEWTON_KRYLOV`.                                                              |
| `na.olf.component.finalMismatchNorm`                | ✓  |    | L2 norm of the per-unit equation mismatches after the last iteration of the last solver run. Not available with `NEWTON_KRYLOV`.                                                                 |
| `na.olf.component.engineTime`                       | ✓  | ✓  | Whole engine run for the component.                                                                                                                                                               |
| `na.olf.component.solverTime`                       | ✓  | ✓  | All solver runs: the initial run and the re-runs triggered by outer loops. For AC, it includes the Jacobian matrix updates and decompositions; for DC, the linear system solving.                |
| `na.olf.component.voltageInitTime`                 | ✓  | ✓  | Voltage initialization before the first solver run. For AC, preparation of the voltage initializer, e.g. a DC load flow with `voltageInitMode` set to `DC_VALUES`; for DC, initialization of the state vector. For AC, copying the initial values into the state vector is done by each solver run and counts in `solverTime`. |
| `na.olf.component.equationSystemCreationTime`      | ✓  | ✓  | Creation of the equation system, target vector (and for AC, equation vector and Jacobian matrix object; the matrix itself is built in the solver). Close to 0 when the context is reused (network cache). |
| `na.olf.component.outerLoop.iterations`             | ✓  | ✓  | Total number of outer loop iterations.                                                                                                                                                            |
| `na.olf.component.outerLoop.lastUnstable`           | ✓  | ✓  | Name of the last outer loop that modified the equation system. Absent if no outer loop did.                                                                                                       |
| `na.olf.component.outerLoop.<name>.iterations`      | ✓  | ✓  | Number of iterations of the outer loop, i.e. the number of times it modified the equation system and triggered a new solver run.                                                                 |
| `na.olf.component.outerLoop.<name>.checkTime`       | ✓  | ✓  | Total time spent checking the outer loop status and modifying the equation system.                                                                                                                |
| `na.olf.component.outerLoop.<name>.solverTime`      | ✓  | ✓  | Total time of the solver re-runs triggered by the outer loop.                                                                                                                                     |

`<name>` is the outer loop name, as used in the [outerLoopNames](parameters.md#outerloopnames) parameter
(e.g. `DistributedSlack`, `ReactiveLimits`). There is one set of keys per outer loop active for the component,
including outer loops that never modified anything (0 iterations).

The component times relate as follows:
- initial solver run time = `solverTime` - sum of the outer loops `solverTime`,
- remaining setup and cleanup time (outer loops initialization and cleanup, slack distribution in DC, realistic voltage
  checks...) = `engineTime` - `solverTime` - sum of the outer loops `checkTime` - `voltageInitTime` - `equationSystemCreationTime`.

The sum of the components `engineTime` is lower than or equal to `na.olf.global.engineTime`. The difference is the
creation and closing of the component contexts, and the components that were not calculated.
