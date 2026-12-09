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
it connects are loaded as one `LfNetwork` and estimated together.

A `MeasurementAggregator` converts the IIDM measurements of the network into `LfMeasurement`s on
the buses and branches of the `LfNetwork`, see [Measurement aggregation](#measurement-aggregation).

Only `estimate` is implemented. `analyseObservability` and `detectBadData` throw an
`UnsupportedOperationException`.

### Parameters

| Parameter | What the provider does with it |
|---|---|
| `voltageInitMode` | All modes are supported, through the voltage initializers of the load flow. With `PREVIOUS_VALUES`, a bus that has no voltage yet starts from the uniform value |
| `zeroInjectionMode` | `IGNORED` and `HIGH_CONFIDENCE_MEASUREMENT` are supported. `EQUALITY_CONSTRAINT` is refused |
| `busInjectionPolicy`, `duplicateMeasurementPolicy`, `relativeStandardDeviationFloor` | Applied when the measurements are aggregated, see [Measurement aggregation](#measurement-aggregation) |
| `unobservablePolicy` | When the measurements do not determine the state at every bus of a component, the whole component is reported `UNOBSERVABLE`, or an exception is thrown under `THROW`. Its observable islands are not estimated separately, so `ESTIMATE_OBSERVABLE_ISLANDS`, the default, behaves as `SKIP_COMPONENT` |
| `componentMode` | Mapped to the component mode of the same name of the load flow. `MAIN_SYNCHRONOUS` is refused on a network with detailed DC equipment |
| `residualThreshold` | Compared with the absolute value of the normalized residual of each measurement |
| `writeResultsToNetwork` | The result is written to the network by the method the API provides |

`checkParameters` returns false for `EQUALITY_CONSTRAINT`, which is the only setting `estimate`
refuses.

### Specific parameters

The settings of the iteration are specific to this implementation. They are set with the
`OpenStateEstimationParameters` extension of `StateEstimationParameters`:

```java
StateEstimationParameters parameters = new StateEstimationParameters();
OpenStateEstimationParameters.create(parameters)
        .setMaxIterations(50)
        .setTolerance(1e-8);
```

| Parameter | Default | Meaning |
|---|---|---|
| `maxIterations` | 30 | The maximum number of iterations. When it is reached, the run ends `DID_NOT_CONVERGE` |
| `tolerance` | 1e-6 | The iteration has converged when the largest change of a state variable in one iteration is below this value, in per unit or radians |
| `maxStep` | 0.35 | The largest change that one iteration applies to a state variable, in per unit or radians. `Infinity` applies every step without scaling it down |
| `excludeCurrentsOnFirstIteration` | `true` | Whether the first iteration ignores current magnitude measurements |

[The solver](#the-solver) explains the last two parameters. The default values can be changed in
the `open-state-estimation-default-parameters` module of the platform configuration.

### Reports

The provider writes the following to the `ReportNode` of the run parameters, for each `LfNetwork`:

- the number of measurements built from the IIDM measurements of the network, with the number of
  IIDM measurements that were ignored for each reason, merged as duplicates or summed into bus
  injections;
- the status and the number of iterations of the estimation, and the reason when the status is
  not `ESTIMATED`.

### Results

| In the result | What it holds |
|---|---|
| `ComponentResult` | One per synchronous component. Components estimated together have the same status and iteration count. Each has its own reference bus and objective function value |
| `BusResult` | One per bus of the bus view, with its voltage and the power of its equipment. The active and reactive power have the sign and scope of `Bus.getP()` and `Bus.getQ()`: positive for consumption, and the reactive power includes the shunt compensators of the bus. The star bus of a three-winding transformer and the bus at the far end of a boundary line do not exist in the network and are left out |
| `BranchResult` | Lines, two-winding transformers, tie lines, and boundary lines that are not part of a tie line. For such a boundary line, side 1 is the network side |
| `ThreeWindingsTransformerResult` | The three legs. The values of a leg without an estimate are `NaN` |
| `InjectionResult` | A shunt compensator, computed from the voltage at its bus. A generator, load or other device when it is the only one at its bus. The estimate gives only the sum of the devices of a bus, so devices that share a bus are not reported. Their sum is in the `BusResult` |
| `MeasurementResult` | One per IIDM measurement that the estimation used, in the sign convention of that IIDM measurement. IIDM measurements that were summed into a bus injection or merged as duplicates all carry the values of the resulting `LfMeasurement` |
| `QuantityAccuracy` | The standard deviation of each estimated voltage magnitude. The accuracy of flows and injections is not reported yet |

A component whose status is not `ESTIMATED` contributes only its `ComponentResult`, because the
state at which its iteration stopped is not an estimate.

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

One voltage angle per synchronous component is fixed as the reference. It is not an unknown and
has no column in the gain matrix.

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

`WlsStateEstimator` builds the measurement model and reports the result. The minimization is done
by a `WlsSolver`, which the estimator gets from a `WlsSolverFactory`. This is the same pattern as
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

The accuracy of an estimate is computed with a factorization from the same solver, through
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

## How a run can end

`WlsResult.getStatus()` returns a `ComponentResult.Status` of the Core API. `ESTIMATED` means
that the iteration met the tolerance. The three other statuses are kept apart, because each
requires a different reaction from the user:

- `UNOBSERVABLE`: the gain matrix could not be factorized. This happens when the measurements do
  not determine the state. Two cases are detected before any factorization, because round-off can
  let a numerical factorization succeed on them. The first is when no measurement depends on any
  state variable. The second is when the measurements of a group of buses relate their angles to each
  other but not to a reference bus. For such a run no accuracy is reported, no residual can be
  tested, and the redundancy of every measurement is `NaN`.
- `FAILED`: the weighted sum of squared residuals grew in two successive iterations. Gauss-Newton
  on a non-linear model can overshoot once and recover, so one worse iteration is tolerated. Two
  in a row are treated as divergence, and the run is stopped. This status tells a diverging run
  from one that only converges slowly. A run also ends `FAILED` when a derivative, a residual or
  a state update is not a finite number.
- `DID_NOT_CONVERGE`: the maximum number of iterations was reached before the tolerance was met,
  and the run was not stopped as diverging. The objective is not necessarily decreasing at that
  point, because an iteration that gets worse once and then recovers is not stopped. The standard
  deviations are still reported. They are computed from the gain matrix at the state where the
  iteration stopped.

`getStatusText()` explains why a run ended `UNOBSERVABLE` or `FAILED`. It is empty otherwise.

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
  run ends `FAILED`.

## What the estimate comes with

Besides the state, the result holds the quantities computed from it:

- the active power, the reactive power and the current magnitude at both ends of every branch;
- the active and reactive power injected at every bus by its devices together, positive for
  generation. Shunt compensators are part of the network model, so their power is not included
  in this injection.

A quantity that depends on a bus whose state the measurements do not determine is `NaN`.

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
  number of measurements minus the number of unknowns. These are the two inputs of a chi-square test.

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
