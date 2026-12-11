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

## What the times measure

**`na.olf.global.totalTime`**, measured by the load flow provider:
- reading and logging the parameters, building the AC or DC load flow parameters,
- building the LfNetworks from the IIDM network,
- for each component: creating its context, running the engine (`engineTime`), closing its context,
- writing the results back to the IIDM network (voltages, flows, regulation states, slack and reference terminals,
  flows of zero impedance branches),
- building the result.

**`na.olf.component.engineTime`**, from the start of the engine run to the building of its result:
- AC:
  - `voltageInitTime`, `solverTime` and the outer loops `checkTime`, detailed below,
  - checking that at least one bus has a generator voltage control,
  - creating the equation system, target and mismatch vectors and the Jacobian matrix object, the first time the
    component context is used (with the network cache, contexts are reused between runs),
  - creating the solver, initializing and cleaning up the outer loops,
  - with `voltageRemoteControlRobustMode`, the realistic voltage check postponed after the last outer loop able to fix
    an unrealistic state.
- DC:
  - `solverTime` and the outer loops `checkTime`, detailed below,
  - creating the equation system and target vector, the first time the component context is used,
  - initializing the state vector, distributing the initial slack mismatch,
  - writing each solution to the LfNetwork,
  - initializing and cleaning up the outer loops.

**`na.olf.component.voltageInitTime`** (AC), preparation of the voltage initializer, depending on the voltage
initialization mode:
- `UNIFORM_VALUES`, `PREVIOUS_VALUES`: negligible,
- `DC_VALUES`: a DC load flow,
- `voltageInitModeOverride` set to `VOLTAGE_MAGNITUDE`: a linear system solved for the voltage magnitudes,
- `voltageInitModeOverride` set to `FULL_VOLTAGE`: both of the above.

Copying the initial values into the state vector is done at the start of each solver run, and counts in `solverTime`.

**`na.olf.component.solverTime`**, all solver runs: the initial run and the re-runs triggered by outer loops.
- AC, each run:
  - initializing the state vector, from the voltage initializer for the initial run, from the previous values for re-runs,
  - the solver iterations: equations and Jacobian evaluation, LU decomposition, linear system solving, state vector
    scaling, convergence test,
  - writing the solution to the LfNetwork, if converged,
  - the realistic voltage check, unless postponed (see `engineTime`).
- DC, each run: building and LU decomposing the Jacobian matrix when needed, solving the linear system.

**`na.olf.component.outerLoop.<name>.checkTime`**, all calls to the outer loop check: evaluating whether the outer
loop is stable and, if not, modifying the equation system or its targets (e.g. PV to PQ bus switching for
`ReactiveLimits`, active power distribution for `DistributedSlack`, sensitivity computation for incremental controls).

**`na.olf.component.outerLoop.<name>.solverTime`**, the part of `solverTime` spent in the solver re-runs triggered
by this outer loop.

The times relate as follows:
- initial solver run time = `solverTime` - sum of the outer loops `solverTime`,
- `engineTime` - `voltageInitTime` - `solverTime` - sum of the outer loops `checkTime` = the other items listed in
  `engineTime`.
