# State estimation

An AC weighted least squares state estimator. It uses the same network model, equation terms
and linear algebra as the load flow.

```{warning}
The state estimator is a **beta feature** under active development. Future releases may introduce
breaking changes without backward compatibility.
```

## Running it

The state estimator is provided by the `powsybl-open-state-estimation` module:

```xml
<dependency>
    <groupId>com.powsybl</groupId>
    <artifactId>powsybl-open-state-estimation</artifactId>
    <version>${powsybl-network-analysis.version}</version>
</dependency>
```

PowSyBl Core defines a
[state estimation API](inv:powsyblcore:*:*#simulation/state_estimation/index). The API does not
depend on a solver. It defines three operations that a provider implements,
`analyseObservability`, `estimate` and `detectBadData`, and the parameters and results they use.
`OpenStateEstimationProvider` is such a provider. It is registered under the name `OpenLoadFlow`:

```java
StateEstimationResult result = StateEstimation.find("OpenLoadFlow")
        .estimate(network, new StateEstimationParameters());
```

The measurements are read from the `Measurements` extension of the equipment of the network.
Each synchronous component in scope is loaded as an `LfNetwork` in the bus view and estimated by
a `WlsStateEstimator`. When the network holds detailed DC equipment, the synchronous components
it connects are loaded as one `LfNetwork`. Each of them still has its own status.

A `MeasurementAggregator` converts the IIDM measurements of the network into `LfMeasurement`s on
the buses and branches of the `LfNetwork`, see [Measurement aggregation](#measurement-aggregation).

`analyseObservability` and `estimate` are implemented. Both aggregate the measurements in the
same way. With the same parameters, the observable islands of an estimation are therefore the
observable islands that the observability analysis returns. `detectBadData` throws an
`UnsupportedOperationException`.

### Parameters

| Parameter | What the provider does with it |
|---|---|
| `voltageInitMode` | All modes are supported, through the voltage initializers of the load flow. With `PREVIOUS_VALUES`, a bus that has no voltage yet starts from the uniform value |
| `zeroInjectionMode` | `IGNORED` and `HIGH_CONFIDENCE_MEASUREMENT` are supported. `EQUALITY_CONSTRAINT` is refused |
| `busInjectionPolicy`, `duplicateMeasurementPolicy`, `relativeStandardDeviationFloor` | Applied when the measurements are aggregated, see [Measurement aggregation](#measurement-aggregation) |
| `unobservablePolicy` | Applies to a synchronous component that is not fully observable, see [Estimating a network that is not fully observable](#estimating-a-network-that-is-not-fully-observable). With `ESTIMATE_OBSERVABLE_ISLANDS`, the default, each observable island of the component is solved separately. With `SKIP_COMPONENT`, the status of the component is `UNOBSERVABLE`. With `THROW`, a `PowsyblException` is thrown |
| `componentMode` | Mapped to the component mode of the same name of the load flow. `MAIN_SYNCHRONOUS` is refused on a network with detailed DC equipment |
| `residualThreshold` | Compared with the absolute value of the normalized residual of each measurement |
| `writeResultsToNetwork` | The result is written to the network by the method the API provides |

`checkParameters` returns false for `EQUALITY_CONSTRAINT`, and for a `maxRealisticVoltage` that
is not above `minRealisticVoltage`, see [Specific parameters](#specific-parameters). `estimate`
throws an `IllegalArgumentException` for both.

### Specific parameters

The settings of the iteration and the range of realistic voltage magnitudes are specific to this
implementation. They are set with the `OpenStateEstimationParameters` extension of
`StateEstimationParameters`:

```java
StateEstimationParameters parameters = new StateEstimationParameters();
OpenStateEstimationParameters.create(parameters)
        .setMaxIterations(50)
        .setTolerance(1e-8);
```

| Parameter | Default | Meaning |
|---|---|---|
| `maxIterations` | 30 | The maximum number of iterations of one run of the solver on an island. An island that reaches it without converging ends `DID_NOT_CONVERGE` and is not estimated. An island that is iterated again after a sign change has the same maximum for its second run, and its iteration count is the sum of both runs, see [Checks on the estimated voltages](#checks-on-the-estimated-voltages) |
| `tolerance` | 1e-6 | The iteration has converged when the largest change of a state variable in one iteration is below this value, in per unit or radians |
| `maxStep` | 0.35 | The largest change that one iteration applies to a state variable, in per unit or radians. `Infinity` applies every step without scaling it down |
| `excludeCurrentsOnFirstIteration` | `true` | Whether the first iteration ignores current magnitude measurements |
| `minRealisticVoltage` | 0.5 | The lowest voltage magnitude that is realistic, in per unit. An island whose iteration converges to a voltage magnitude outside the realistic range ends `FAILED`, see [Checks on the estimated voltages](#checks-on-the-estimated-voltages) |
| `maxRealisticVoltage` | 2 | The highest voltage magnitude that is realistic, in per unit. It must be above `minRealisticVoltage` |

[The solver](#the-solver) explains `maxStep` and `excludeCurrentsOnFirstIteration`. The default
values can be changed in the `open-state-estimation-default-parameters` module of the platform
configuration.

### Reports

An estimation writes the following to the `ReportNode` of the run parameters, for each `LfNetwork`:

- The number of measurements built from the IIDM measurements of the network, with the number of
  IIDM measurements that were ignored for each reason, merged as duplicates or summed into bus
  injections.
- The observability summary, with the number of measurements that the estimation does not use.
  The observability summary gives the number of observable buses, the number of observable
  islands and the number of unobservable branches. These numbers count the buses and branches of
  the `LfNetwork`. They include the star bus and the legs of a three-winding transformer, and the
  bus at the far end of a boundary line. This item is written before the estimation starts, so it
  is also in the report when an exception is thrown under the `THROW` policy.
- The status and the number of iterations of each synchronous component. When the component has
  one observable island and the status is `FAILED`, the reason follows. When the component has
  several observable islands, one line follows for each island that is not estimated, with its
  status and, for `FAILED`, the reason. For the status `UNOBSERVABLE`, the reason is the item
  above. When the `LfNetwork` holds several synchronous components, the status of each one is
  written under a line that gives its number.

An observability analysis writes the first two items.

### Results

| In the result | What it holds |
|---|---|
| `ComponentResult` | One per synchronous component, with its own status, iteration count, objective function value and reference buses. A component has one reference bus per island that the result contains, sorted by decreasing number of buses of their island |
| `BusResult` | One per bus of the bus view that is in an island that the result contains, with its voltage and the power of its equipment. The active and reactive power have the sign and scope of `Bus.getP()` and `Bus.getQ()`: positive for consumption, and the reactive power includes the shunt compensators of the bus. The star bus of a three-winding transformer and the bus at the far end of a boundary line do not exist in the network, so they have no result |
| `BranchResult` | Lines, two-winding transformers, tie lines, and boundary lines that are not part of a tie line. For such a boundary line, side 1 is the network side |
| `ThreeWindingsTransformerResult` | The three legs. The values of a leg without an estimate are `NaN` |
| `InjectionResult` | A shunt compensator, computed from the voltage at its bus. A generator, load or other device when it is the only one at its bus. The estimate gives only the sum of the devices of a bus, so devices that share a bus are not reported. Their sum is in the `BusResult` |
| `MeasurementResult` | One per IIDM measurement that the estimation used, in the sign convention of that IIDM measurement. IIDM measurements that were summed into a bus injection or merged as duplicates all carry the values of the resulting `LfMeasurement` |
| `QuantityAccuracy` | The standard deviation of each estimated voltage magnitude. The accuracy of flows and injections is not reported yet |

A component whose status is not `ESTIMATED` contributes only its `ComponentResult`, see
[How a run can end](#how-a-run-can-end). A component that is `ESTIMATED` contributes the results
of its estimated islands. When the `LfNetwork` of such a component is not fully observable, the
status text of the component starts with the observability summary.

### Observability result

`analyseObservability` returns an `ObservabilityResult` of the Core API. Its status is always
`COMPLETED`. The analysis of a network that has no observable island is also completed, and all
its islands are `NON_OBSERVABLE`. The analysis itself is described in
[Observability](#observability).

| In the result | What it holds |
|---|---|
| `ObservableIsland` | The buses of the bus view in one island, with the status `OBSERVABLE` or `NON_OBSERVABLE`. The islands are numbered from 1 over all synchronous components. These numbers can differ from the island numbers in the status text and in the report of an estimation, which number the islands of each `LfNetwork` from 1. The star bus of a three-winding transformer and the bus at the far end of a boundary line do not exist in the network, so they are not in the result |
| `ElementObservability` of a branch | A line, a two-winding transformer, a tie line or a boundary line is observable when the buses it is connected to are in the same observable island. A three-winding transformer is observable when its three legs are. A branch between two observable islands is unobservable, because the angle difference between the two islands is unknown |
| `ElementObservability` of an injection | A generator, a load, a shunt compensator or another device is observable when its bus is in an observable island |
| `QuantityRedundancy` | One per measured quantity that the analysis uses, see below |

`QuantityRedundancy.isRedundant()` is `false` for a critical measurement. A measurement is
critical when its island is not observable without it. An error in a critical measurement cannot
be detected. The redundancy of a measurement of an `LfNetwork` is given to IIDM equipment as
follows:

- A flow measurement: to its branch, at the measured side. A three-winding transformer has one
  entry per leg. A boundary line is an injection in IIDM, so its entry has no side.
- A bus injection: to every device of the bus that the injection accounts for. The analysis knows
  only the sum of the powers of these devices.
- A voltage measurement: to every device and shunt compensator of the bus. The IIDM observability
  extensions hold a voltage quality on injections only, and the result follows them.

A quantity has no entry in these cases:

- it has no measurement;
- its measurement is not used;
- it is a current magnitude;
- it is a flow at the connected end of a branch that is open at the other end;
- it is the voltage of a bus that has no device and no shunt compensator.

With the bus injection policy `SUM_METERED`, a device without measurement is part of the bus
injection with a power of zero, so it has the entry of that injection.

IIDM measurements that were merged as duplicates count as one measurement, as they do in the
estimation. All of them are critical when the merged measurement is critical. With the duplicate
measurement policy `KEEP_ALL`, each of them is a measurement of its own, and none of them is
critical.

Equipment that is disconnected, or outside the components in scope, has no entry in the result.

## What is implemented

The supported measurements are:

- the voltage magnitude at a bus;
- the active and reactive power injection at a bus;
- the active and reactive power flow at one side of a branch;
- the current magnitude at one side of a branch.

The estimate is computed by a Gauss-Newton iteration on the normal equations. It starts from a
flat profile unless another start is requested. `WlsStateEstimator.init` takes a
`VoltageInitializer`, so the initializers of the load flow can be used: uniform values, the
voltages already in the network, or a DC load flow.

One voltage angle per observable island is fixed as the reference. It is not an unknown and has
no column in the gain matrix. A fully observable synchronous component is one island, and its
reference bus is the one the load flow would use.

A branch that is open at one end still carries its charging current. A measurement at its connected
end is modeled with the open-branch terms of the load flow. If such a branch has no shunt
admittance, it carries no current. A current measurement at its connected end then does not depend
on the state, and its whole value remains in its residual.

The measurement model is an `EquationSystem` with one equation per measured quantity, identified
by an `AcEquationType`. The equations are built from the existing AC flow terms of this
repository. The measurement Jacobian is a `JacobianMatrix` over that equation system. The
estimator therefore evaluates and differentiates the network with the same code as the load
flow. All matrices are created by the `MatrixFactory` given to the estimator. The default is
`SparseMatrixFactory`.

## The solver

`WlsStateEstimator` builds the measurement model, runs the observability analysis and builds the
result. The minimization on each observable island is done by a `WlsSolver`, which the estimator
gets from a `WlsSolverFactory`. This is the same pattern as
in the AC load flow, which gets its Newton-Raphson, Newton-Krylov or fast decoupled solver from
an `AcSolverFactory`. `GaussNewtonFactory` is the default and the only implementation so far.

A solver works on a `WlsProblem`, which gives it:

- the measurements and their weights;
- the unknowns;
- the residuals at the current state;
- the matrix `W^(1/2) H^T`, restricted to the unknowns.

Every formulation of the normal equations can be computed from that matrix. How a solver uses it
is not prescribed. `GaussNewton` passes it to a `GainFactorization`. `LuGainFactorization`, the
default, computes `G` and factorizes it by LU decomposition. Another factorization, for example
a sparse Cholesky factorization that works directly on the scaled Jacobian, would be another
`GainFactorization` given to `GaussNewtonFactory`. Another algorithm, for example
Levenberg-Marquardt, would be another `WlsSolver`.

The accuracy of an estimate is computed with a factorization from a solver of the same factory, through
`WlsSolver.factorizeGain`. The iteration and the accuracy computation therefore use the same
linear algebra.

`WlsParameters` holds two safeguards of the iteration:

- The first iteration ignores current magnitude measurements. The derivative of a current magnitude
  is undefined when the current is zero, and at a flat start the current is zero in every branch
  without shunt admittance. The other measurements must therefore determine the state without the
  current measurements.
- A step is scaled down when its largest component exceeds 0.35, in per unit or radians. All
  components are scaled by the same factor, so the direction of the step is kept. This reduces
  the risk that an iteration started far from the solution overshoots and diverges.

## Observability

A bus is observable when the measurements determine its voltage magnitude, and its angle relative
to a reference bus. `ObservabilityAnalysis` classifies the buses of a network into observable
islands and islands that are not observable. It uses only the type and the element of each
measurement. It does not use the measured values and solves no equations. It can therefore run
before an estimation, and its result does not depend on whether an estimation would converge.

The analysis uses the decoupling of active power and angles from reactive power and voltage
magnitudes. Active power measurements make angles observable. Reactive power and voltage
measurements make voltage magnitudes observable. The two decoupled problems have the same
structure:

- A flow relates the two ends of its branch.
- An injection relates its bus to all neighboring buses.
- A set of buses is observable in one problem when its branches contain a spanning tree in which
  each branch is assigned a different measured quantity. A flow can only be assigned to its own
  branch. An injection can be assigned to any one branch at its bus.

This is the condition of Krumpholz, Clements and Davis (*Power System Observability: A Practical
Algorithm Using Network Topology*, IEEE Trans. PAS-99(4), 1980). A candidate is a branch together
with a measured quantity that can be assigned to it. A set of candidates whose branches contain
no cycle is independent in a graphic matroid. A set of candidates that uses no measured quantity
twice is independent in a partition matroid. `MeasurementForest` computes a set that is
independent in both and has the largest possible number of candidates, with shortest augmenting
paths. In the reactive problem, flows and injections give only the differences between voltage
magnitudes. A voltage measurement connects its bus to an additional ground node, and only the
buses of the tree that contains the ground node are observable.

A branch between two trees is unobservable. A flow that is measured on such a branch is removed.
An injection at one of its ends includes the unknown flow of that branch, so the injection is
removed too. The forests are then computed again. This is repeated until no more branches become
unobservable. The branches that are left connect the buses into islands, and no measurement that
is kept in an island depends on a bus outside it. The islands can be solved separately for this
reason. An island is observable when it also has a voltage measurement.

`LfObservabilityResult` holds the result:

- The islands, with their status and their buses. The status is `OBSERVABLE` or `NON_OBSERVABLE`.
  `BORDER`, the third status of the Core API, is never returned. Buses that are not observable
  and that are connected to each other form one island.
- The reference bus of each observable island. It is the first bus of the island that is a
  reference bus of the `LfNetwork`. If the island contains none, it is the first bus of the
  island.
- The unobservable branches: the branches inside an island that is not observable, and the
  branches between two islands.
- For each measurement, whether the estimation of the observable islands uses it.
- For each measurement, whether it is critical. `ObservabilityAnalysis.analyse` searches for the
  critical measurements only on request, because this costs one search per measured quantity. The
  `analyseObservability` operation of the provider requests it, and an estimation does not.

The analysis does not use:

- current magnitude measurements;
- the shunt admittances of branches and buses. With shunt admittances, reactive power depends on
  the voltage magnitudes themselves, and not only on the differences between them. This
  dependence is weak. An island therefore needs a voltage measurement;
- measurements at the connected end of a branch that is open at the other end.

The analysis is conservative. It can classify a bus as not observable although an estimation that
includes the bus has a gain matrix that is not singular. It can also classify a measurement as
critical although its redundancy after an estimation is above zero. The opposite cases occur only
for special values of the branch parameters, and for measurements that the analysis does not use.
The estimation also treats a redundancy below `WlsStateEstimator.MINIMUM_TESTABLE_REDUNDANCY` as
zero. A measurement that is not critical in this analysis can therefore have a redundancy of zero
after an estimation.

### Estimating a network that is not fully observable

A synchronous component is fully observable when it is one observable island: every bus is
observable, and so is every branch that is connected at both ends. A component in which every bus
is observable, but in two islands, is not fully observable, because the angle difference between
the two islands is unknown. A network is fully observable when each of its synchronous components
is.

`WlsStateEstimator.estimate` takes an `UnobservablePolicy` of the Core API. The policy applies to
each synchronous component that is not fully observable. The provider passes the one in the
parameters:

- `THROW`: a `PowsyblException` is thrown.
- `SKIP_COMPONENT`: the status of the component is `UNOBSERVABLE`, and none of its islands is
  solved.
- `ESTIMATE_OBSERVABLE_ISLANDS`, the default: every observable island of the component is solved.

Each island is solved separately. Its problem includes the measurements used in the island. Its
unknowns are the voltage magnitudes and the angles of its buses, without the angle of its
reference bus. The islands have no unknown and no measurement in common. The step of each island
is limited separately, and its convergence is tested separately. A failure on one island does not
prevent the estimation of the others.

`WlsResult.getObservability()` returns the result of the observability analysis, whatever the
status is.

## How a run can end

The estimation of each observable island ends with one of three statuses of
`ComponentResult.Status` of the Core API. `WlsResult.getIslandResults()` returns the status of
each island:

- `ESTIMATED`: the iteration met the tolerance, and every voltage magnitude is realistic.
- `DID_NOT_CONVERGE`: the maximum number of iterations was reached before the tolerance was met,
  and the iteration was not stopped as diverging.
- `FAILED`, in one of four cases:
  - The weighted sum of squared residuals grew in two successive iterations. Gauss-Newton on a
    non-linear model can overshoot once and recover, so one worse iteration is tolerated. Two in
    a row are treated as divergence, and the iteration is stopped.
  - A derivative, a residual or a state update is not a finite number.
  - The gain matrix cannot be factorized. The observability analysis has classified the island
    as observable, so the cause of a singular gain matrix is numerical, and the status text
    states this.
  - The iteration converged to a state with a voltage magnitude outside the realistic range, see
    [Checks on the estimated voltages](#checks-on-the-estimated-voltages).

An island is *estimated* when it ended `ESTIMATED`. The state at which an iteration stopped
without converging is not an estimate, so it is not returned. The load flow follows the same
rule. By default it does not update the network when its iteration did not converge. The state of
the buses of an island that is not estimated is restored to the values it had before the
iteration.

`WlsResult.getSynchronousComponentResults()` returns the status of each synchronous component.
When at least one island of the component was solved, it is the status of its observable island
with the most buses. Of two islands with the same number of buses, the one with the lower number
is taken. A fully observable synchronous component is one island, so its status is the status of
that island.

- `ESTIMATED`: the results contain every estimated island of the component. For each of them
  they hold its buses, the branches with both ends in the island, and its measurements. Some of
  the other observable islands of the component may not be estimated. Those are not in the
  results.
- `DID_NOT_CONVERGE` or `FAILED`: the results contain no island of the component, even if an
  island with fewer buses is estimated.
- `UNOBSERVABLE`: no island of the component was solved. Either the component has no observable
  island, or it is not fully observable and the policy is `SKIP_COMPONENT`. A singular gain
  matrix never gives this status.

The status text of a component depends on its status:

- It is empty when every observable island of the component is estimated.
- With one observable island, it is the reason of a `FAILED` status, and it is empty for
  `DID_NOT_CONVERGE`.
- With several observable islands, it gives the number of islands that are not estimated, and
  the reason for the one of them that has the most buses.
- For `UNOBSERVABLE`, it is the observability summary.

`WlsResult.getStatus()` and `getStatusText()` return the status and the status text of the first
synchronous component. An `LfNetwork` has several synchronous components only when detailed DC
equipment connects them.

### Checks on the estimated voltages

The unknowns of a bus are its voltage magnitude `v` and its angle `phi`. Every power and current
of the measurement model has the same value at `(v, phi)` and at `(-v, phi + 180 degrees)`. The
iteration can therefore converge to a negative voltage magnitude at a bus.

When the iteration on an island has converged, the estimator replaces each negative magnitude by
its absolute value and shifts the angle of that bus by 180 degrees. The powers and currents do
not change. The residual of a voltage measurement at such a bus does change, so in that case the
island is iterated again from the new state.

The estimator then compares each voltage magnitude of the island with the realistic range. The
range is set with the `minRealisticVoltage` and `maxRealisticVoltage` parameters, and its default
is the default range of the load flow, 0.5 to 2 per unit. The star bus of a three-winding
transformer and the bus at the far end of a boundary line are not checked. If a voltage magnitude
is outside the range, the island ends `FAILED`. The status text lists the buses that are outside
the range, with their voltage magnitudes.

Such a state can come from an error in a critical measurement. The estimate reproduces a critical
measurement exactly, so its residual is zero and a bad data detection cannot find the error. The
range check finds the error only when the estimated voltage magnitude is outside the range.

## Limitations

- Branches without impedance. The load flow handles such a branch by making the flow through it
  an unknown. The estimator does not do that yet. A branch enters the gain matrix with the square
  of its admittance, and below a certain impedance the iteration diverges. The estimator
  therefore refuses a network that holds a branch below
  `WlsStateEstimator.MINIMUM_BRANCH_IMPEDANCE`, 1e-6 per unit, and the error message names the
  branch. Loading the network with `LfNetworkParameters.setMinImpedance` and that threshold
  gives such a branch the minimum impedance. The provider loads the network this way. On the
  IEEE 14 bus network, with the impedance of one line that carries 186 MW set to zero, the
  voltages are then recovered to 1e-7 per unit. This is adequate for a few such lines, but not
  for a network loaded at breaker level. A network of four substations loaded with its eleven
  switches diverged with a minimum impedance of 1e-7, and lost 4e-6 per unit of accuracy with
  1e-6. A node-breaker network is therefore estimated through its bus view.
- A current magnitude measurement on a closed branch that carries no current at the estimated state.
  The derivative of the current magnitude is undefined there, as it is at a flat start, and the
  island ends `FAILED`.
- Estimating buses that the observability analysis classifies as not observable. The estimation
  uses the result of the analysis, which is conservative. A network without a voltage measurement
  is not estimated. Two islands that are related only by current magnitude measurements are
  solved separately. In both cases the gain matrix of the full AC model can be non-singular. The
  estimator does not factorize it under any `UnobservablePolicy`.
- The cost of the observability analysis on a network with many unobservable branches. The
  island search computes its forests again each time it finds unobservable branches. When the
  first computation finds none, the search ends there. Otherwise its cost grows with the number
  of computations. A chain of buses that has an injection measurement at every bus except its two
  ends, and no other measurement, needs one computation per branch. The cost then grows with the
  cube of the length of the chain.
- An accuracy per island. The islands are solved separately, but the standard deviations and the
  normalized residuals come from one factorization of the gain matrix over all islands that the
  result contains. When that factorization fails, the standard deviations of all islands are
  `NaN`.
- Returning the estimated islands of a synchronous component whose island with the most buses is
  not estimated.
- The cost of estimating a network with many observable islands. Each island is solved
  separately, but each iteration still computes the Jacobian matrix of the whole network.
- Writing the observability to the IIDM observability extensions.

## What the estimate comes with

Besides the state, the result holds the quantities computed from it:

- the active power, the reactive power and the current magnitude at both ends of every branch
  inside an island that the result contains;
- the active and reactive power injected at every bus of these islands by its devices together,
  positive for generation. Shunt compensators are part of the network model, so their power is not included
  in this injection.

A branch that is unobservable, or outside the islands that the result contains, has no result.
The injection of a bus at the end of an unobservable branch is `NaN`, because the flow of that
branch is unknown.

Each run also reports:

- The standard deviation of every estimated voltage magnitude and angle, computed from the
  diagonal of the inverse of the gain matrix. It depends on where the meters are and how precise
  each one is.
- For each measurement, the residual, the normalized residual and the redundancy. The normalized
  residual is the residual divided by its own standard deviation. It is the value that a bad data
  detection compares with a threshold. The redundancy is the share of an error in the measurement
  that appears in its residual. It is 0 for a measurement that the estimate reproduces exactly, so
  that an error in it cannot be detected.
- For each measurement, the identifiers of the IIDM measurements it was built from. The Core API
  identifies a measurement by these identifiers, and a bad data result uses them to name a suspect
  measurement. A measurement has several identifiers when device measurements were summed into a bus
  injection, or when several meters on one quantity were merged.
- The weighted sum of squared residuals and the number of degrees of freedom, which is the
  number of measurements that have a result minus the number of unknowns. These are the two inputs of a chi-square test.

The inverse of the gain matrix is never computed. Each variance takes one solve with the
factorized gain matrix: one solve per unknown for the state, and one per measured quantity for
the residuals. These solves are done once, after the iteration. The gain matrix is available
through `getGainMatrix()` for a caller that needs more.

## How it builds on the load flow

The estimator uses the following classes of the load flow through their public API:

- the AC flow terms and `AcEquationType` from `ac.equations`;
- `EquationSystem`, `JacobianMatrix`, `Variable`, `VariableSet` and `StateVector` from
  `equations`;
- `LfNetwork` and its elements;
- `Networks`, for loading and for terminal lookup;
- `PerUnit`;
- `Matrix` and its factories, for all linear algebra.

Two points about these classes matter for a measurement model:

- A measurement Jacobian has more rows than columns. `JacobianMatrix` accepts such a system. Only
  its LU decomposition requires a square one, and the estimator does not use it.
- A current magnitude measurement is an equation of type `BRANCH_TARGET_I1` or `BRANCH_TARGET_I2`.
  The load flow does not create equations of these types. It attaches its current magnitude
  terms to the branch as `Evaluable`s.

The estimator builds the gain matrix `G = H^T W H` itself, because the normal equations are
solved with `G`. `W` is diagonal, so `G` is the product of `W^(1/2) H^T`, a scaled copy of the
Jacobian, with its own transpose, computed by one `Matrix.times`. The scaled copy is built again
at each iteration. The reason is that a dense matrix iterates only over its non-zero values, and
a derivative that is exactly zero at a flat start is no longer zero after one step.

## Measurement aggregation

`MeasurementAggregator` classifies equipment by how `LfNetwork` models it, which sometimes
differs from its IIDM class:

- A static var compensator is a generator in `LfNetwork`. Its measurement is summed into the bus
  injection like the measurement of any other device.
- An AC/DC converter is not an injection in IIDM. The measurement at its AC terminal is summed into
  the bus injection as well. Nothing on its DC side is estimated.
- A shunt compensator is part of the network admittance. The injection equation already contains
  its term, so its measurement is not used.
- A boundary line is an injection in IIDM and a branch in `LfNetwork`, alone or as part of a tie
  line. Its measurement is a branch flow.

A bus without any device injects no power. By default this is entered as a measurement of value zero
with a small standard deviation. The star bus of a three-winding transformer is always such a
bus.

Two meters that read the same quantity at the same place have the same equation and the same row
of `H`. They differ in their value and in their standard deviation. By default
`MeasurementAggregator` merges them by inverse variance. `DuplicateMeasurementPolicy` can be set
to keep both instead. In both cases each resulting `LfMeasurement` has its own residual, and a
merged `LfMeasurement` names every IIDM measurement it was built from.

Several meters on one device at a bus are handled differently. They are always merged by inverse
variance into one measurement of that device, before the devices are summed into the bus injection.
The policy does not apply to them.

Merging assumes that the measurements agree. When merged measurements are more than three standard
deviations apart, a warning is logged, because the merged value then lies between them with a
smaller standard deviation than either.

A relative standard deviation floor grows with the measurement it applies to. A grossly wrong measurement
therefore gets a larger standard deviation and a smaller normalized residual, which can hide it
from a bad data detection.
