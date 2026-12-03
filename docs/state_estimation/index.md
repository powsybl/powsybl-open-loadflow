# State estimation

An AC weighted least squares state estimator built on the same network model, equation
terms and linear algebra the load flow uses.

The code is experimental. It exists to show which parts of this repository a state estimator
reuses, ahead of the module split described in
[#1525](https://github.com/powsybl/powsybl-open-loadflow/pull/1525).

## Running it

PowSyBl Core has a solver-agnostic `state-estimation-api` module since
[powsybl-core#4144](https://github.com/powsybl/powsybl-core/pull/4144). It defines three
operations behind one provider, `analyseObservability`, `estimate` and `detectBadData`,
along with the parameters and results they exchange. `OpenStateEstimationProvider` is such a
provider, registered under the name `OpenLoadFlow`:

```java
StateEstimationResult result = StateEstimation.find("OpenLoadFlow")
        .estimate(network, new StateEstimationParameters());
```

The measurements are read from the `Measurements` extension of the equipment of the network.
Each synchronous component in scope is loaded as an `LfNetwork` in the bus view, and estimated by
a `WlsStateEstimator`. Where the network holds detailed DC equipment, the synchronous components
it ties together are loaded as one `LfNetwork` and estimated together.

Only `estimate` is implemented. `analyseObservability` and `detectBadData` throw an
`UnsupportedOperationException`.

### Parameters

| Parameter | What the provider does with it |
|---|---|
| `voltageInitMode` | every mode, through the voltage initializers of the load flow. With `PREVIOUS_VALUES` a bus that holds no voltage yet starts flat |
| `zeroInjectionMode` | `IGNORED` and `HIGH_CONFIDENCE_MEASUREMENT`. `EQUALITY_CONSTRAINT` is refused |
| `busInjectionPolicy`, `duplicateMeasurementPolicy`, `relativeStandardDeviationFloor` | applied where the measurements are aggregated |
| `unobservablePolicy` | a component the measurements do not determine at every bus is reported `UNOBSERVABLE` as a whole, or refused under `THROW`. Its observable islands are not estimated on their own, so `ESTIMATE_OBSERVABLE_ISLANDS`, the default, behaves as `SKIP_COMPONENT` |
| `componentMode` | the component mode of the same name the load flow has. `MAIN_SYNCHRONOUS` is refused on a network with detailed DC equipment |
| `residualThreshold` | compared with the absolute normalized residual of each measurement |
| `writeResultsToNetwork` | the result is written with the write-back the API provides |

`checkParameters` returns false for `EQUALITY_CONSTRAINT`, the one setting `estimate` refuses.
The tolerance, the iteration cap and the two safeguards held by `WlsParameters` keep their
defaults. There is no parameter extension for them yet.

### Results

| In the result | What it holds |
|---|---|
| `ComponentResult` | one per synchronous component. Those estimated together share a status and an iteration count, and each has a reference bus and an objective function value of its own |
| `BusResult` | every bus of the bus view. The star bus of a three winding transformer and the far end of a boundary line are no buses of the network and are left out |
| `BranchResult` | lines, two winding transformers and tie lines, and a boundary line that is not half of a tie line, with the network at side 1 |
| `ThreeWindingsTransformerResult` | the three legs, `NaN` at a leg with no estimate |
| `InjectionResult` | a shunt compensator, from the voltage at its bus, and a generator, load or other device that is the only one at its bus. The estimate holds the devices of a bus as their sum, so devices that share a bus are not reported |
| `MeasurementResult` | one per IIDM measurement that went into a reading, in the sign convention of the meter. Meters summed into a bus injection or merged as duplicates each carry the values of that one reading |
| `QuantityAccuracy` | the standard deviation of each estimated voltage magnitude. The accuracy of a flow or an injection needs the same propagation applied to its terms and is not reported yet |

A component that did not end `ESTIMATED` contributes its `ComponentResult` and nothing else,
since the state its iteration stopped on is not an estimate.

## What is implemented

Voltage magnitude, active and reactive injection, and active and reactive flow measurements,
each at a bus or at one side of a branch, alongside current magnitude. Gauss-Newton
iteration on the normal equations, from a flat start unless another is asked for.
`WlsStateEstimator.init` takes a `VoltageInitializer`, so the load flow's own starts apply
unchanged: uniform values, the voltages the network already holds, or a DC load flow. One angle
per synchronous component is held fixed as the reference, and it gets no column in the gain
matrix. A branch open at one end still carries its own charging, and a reading at its connected
end is modeled with the load flow's open-branch terms. One without shunt admittance carries
nothing, so a current reading at its connected end cannot move the state and stays whole in its
residual.

The measurement model is an `EquationSystem` keyed on `AcEquationType`, holding one equation
per measured quantity, built out of this repository's existing AC flow terms. The
measurement Jacobian comes from a `JacobianMatrix` over that system, so the estimator and
the load flow differentiate a network with the same code they interpret it with. Every
matrix is created through the `MatrixFactory` the estimator is given, and the default is
`SparseMatrixFactory`.

## The solver

`WlsStateEstimator` builds the measurement model and reports the result. The minimization
itself sits behind `WlsSolver`, which the estimator gets from a `WlsSolverFactory`, the way
the AC load flow gets its Newton-Raphson, Newton-Krylov or fast decoupled solver from an
`AcSolverFactory`. `GaussNewtonFactory` is the default and the only implementation so far.

A solver works on a `WlsProblem`: the readings, their weights, the unknowns, the residuals at
the current state, and `W^(1/2) H^T` over the unknowns, which is the one matrix every
formulation of the normal equations starts from. What a solver does with that matrix is its
own business. `GaussNewton` hands it to a `GainFactorization`, and `LuGainFactorization` forms
`G` and decomposes it by LU. A different factorization, such as a sparse Cholesky one working
from the scaled Jacobian, is another `GainFactorization` given to `GaussNewtonFactory`. An
algorithm that iterates differently, such as Levenberg-Marquardt, is another `WlsSolver`.

The accuracy of an estimate is worked out with the factorization of the solver that produced
it, through `WlsSolver.factorizeGain`, so the two never disagree about the linear algebra.

Two safeguards of the iteration are settings of `WlsParameters`, with pandapower's values as
defaults:

- the first iteration leaves current magnitude readings out. The derivative of a current
  magnitude is undefined where the current is zero, which is where a flat start puts every
  branch without a shunt admittance. The other readings therefore have to determine the state
  on their own, as they do for pandapower;
- a step whose largest component exceeds 0.35, per unit or radians, is scaled down to it. The
  direction is kept, so an iteration started far from the answer does not overshoot into
  divergence.

## How a run can end

`WlsResult.getStatus()` returns the `ComponentResult.Status` of the Core API.
`ESTIMATED` means the iteration met the tolerance. The other three are distinguished rather
than lumped together, because they call for different things from whoever reads them:

- `UNOBSERVABLE` when the gain matrix cannot be decomposed, which is what a measurement set
  that does not determine the state looks like numerically. Two cases are caught before any
  decomposition, because a numerical one does not reliably refuse them: readings that reach no
  state variable at all, and buses whose readings tie their angles to each other but to no
  reference bus. Nothing is reported about the accuracy of such a run, no residual of it can
  be tested, and the redundancy of every reading is `NaN`;
- `FAILED` when the weighted sum of squared residuals grows in two successive iterations.
  Gauss-Newton on a non-linear model can overshoot once and recover, so a single worse
  iteration says nothing, but a run walking away from the answer is worth stopping and worth
  telling apart from one that merely ran slowly. A derivative, a residual or a state update
  that is not a finite number ends the run the same way;
- `DID_NOT_CONVERGE` when the iteration cap arrives before the tolerance is met and the run
  was not stopped as diverging. The fit need not be improving at that point, since an iteration
  that gets worse once and then recovers is not stopped. The accuracy of the estimate survives
  that, since it follows from where the meters are rather than from how far the iteration got.

`getStatusText()` says why a run ended `UNOBSERVABLE` or `FAILED` and is empty otherwise.

## What is not supported yet

- A branch without impedance as the load flow carries it, through the flow across it as an
  unknown of its own. A branch enters the gain matrix with its admittance squared, so the
  estimator refuses a network holding one below `WlsStateEstimator.MINIMUM_BRANCH_IMPEDANCE`,
  1e-6 per unit, and names it. Loading the network with `LfNetworkParameters.setMinImpedance`
  and that threshold gives such a branch the smallest impedance the estimate still resolves,
  and the provider loads it that way. On
  the IEEE 14 bus network with one line emptied of its impedance and carrying 186 MW, that
  recovers the voltages to 1e-7 per unit. It covers the occasional line, not a network loaded at
  breaker level: a four substation network loaded with its eleven switches already diverged at
  1e-7 and cost 4e-6 per unit of accuracy at 1e-6. A node-breaker network is estimated through
  its bus view;
- A current magnitude reading on a closed branch that carries no current at the estimated
  state. Its derivative is as undefined there as at a flat start, and the run ends `FAILED`.

## What the estimate comes with

The state comes with what follows from it: the active and reactive power and the current
magnitude at both ends of every branch, and at every bus the active and reactive power its
devices inject together, positive for generation. Shunt compensators belong to the network
model, so what they draw is not part of that injection. A quantity that depends on a bus no
reading reaches is `NaN`.

Beyond those, each run reports what the measurement configuration allows:

- the standard deviation of every estimated bus voltage and angle, which is the diagonal of
  the inverse of the gain matrix. It follows from where the meters are and how precise each
  one is, and not at all from what they read;
- per reading, the residual against the estimate, the share of its own variance that
  residual kept, and the residual divided by its own standard deviation. That last one is
  what a bad data detection compares against a threshold, and the share is what tells a
  reading whose error would show up from one the estimate reproduces no matter what it says;
- the identifiers of the IIDM measurements each reading was built from, which is how the
  Core API names a reading and therefore how a bad data result names a culprit. There can be
  several, where device readings were summed into a bus injection or where two meters on one
  quantity were merged;
- the weighted sum of squared residuals and the readings in excess of the unknowns, which
  are the two arguments of a chi-square test.

The inverse of the gain matrix is never formed. A variance is one
triangular solve against an already factorized gain matrix, which costs a solve per unknown
and a solve per measured quantity once the iteration has converged. The gain matrix itself is
reachable through `getGainMatrix()` for anything that needs more than that.

## What it reuses, and what it does not

Reused as published API: the AC flow terms and `AcEquationType` of `ac.equations`,
`EquationSystem`, `JacobianMatrix`, `Variable`, `VariableSet` and `StateVector` from
`equations`, `LfNetwork` and its elements, `Networks` for loading and terminal lookup,
`PerUnit`, and `Matrix` with its factories for every piece of linear algebra.

Three things had to give before the equation system could carry a measurement model.
[#1559](https://github.com/powsybl/powsybl-open-loadflow/pull/1559) did two of them.
`JacobianMatrix` used to refuse a non-square system outright, although only its LU
decomposition needs one, and a measurement Jacobian is taller than it is wide. And the branch
power control equations shared one equation type across both ends, so the two sides of a
branch could not be two measured quantities. The third is here: `AcEquationType` gained
`BRANCH_TARGET_I1` and `BRANCH_TARGET_I2`, because the load flow builds current magnitude
terms but hangs them off the branch as `Evaluable`s rather than keying an equation on them,
so a current reading had no type to be held under. None of the three is specific to state
estimation.

What is assembled here rather than taken from the load flow is the gain matrix `G = H^T W H`.
`JacobianMatrix` keeps a factorization of itself, which is the right thing for a load flow
and the wrong one here, because what gets solved repeatedly is `G`, not `H`. Since `W` is
diagonal, its square root folds into both factors, so `G` is one `Matrix.times` of a scaled
copy of `H` with that copy's own transpose. The scaled copy is rebuilt each iteration rather
than refilled, because a dense matrix iterates the values that are not zero rather than the
structure holding them, and a derivative that is exactly zero at a flat start stops being one
a step later.

`MeasurementAggregator` sorts equipment by how `LfNetwork` carries it, which is not always how
IIDM classes it. A static var compensator is a generator there, so its reading sums into the bus
injection like any other device's. So does the reading at the AC terminal of an AC/DC converter,
which is no injection in IIDM, and nothing on its DC side is estimated. A shunt compensator sits in the network admittance, so the
injection equation already holds its term and its reading is left out. A boundary line is an
injection in IIDM and a branch in `LfNetwork`, alone or as half of a tie line, so its reading is
a branch flow.

A bus with no device injects nothing, and by default that enters as a zero-valued reading with
a small standard deviation. The star bus of a three winding transformer is such a bus by
construction, and it is the one pandapower always treats this way.

Two meters reading the same quantity at the same place share an equation and a row of `H`,
and differ in what they read and how far each is trusted. `MeasurementAggregator` merges them
by inverse variance before that point, which is what pandapower does and what keeps the two
implementations comparable, and `DuplicateMeasurementPolicy` can be set to keep both instead.
Either way each reading keeps its own residual, and a merged one names every meter behind it.

Several meters on one device at a bus are a different case. They are always merged by inverse
variance into one reading of that device before the devices are summed into the bus injection,
whatever the policy says.

Merging assumes the readings agree. A warning is logged when merged readings lie more than three
standard deviations apart, since the merged value then sits between them with a smaller standard
deviation than either.

A relative standard deviation floor grows with the reading it applies to. A grossly wrong reading
therefore gets a larger standard deviation and a smaller normalized residual, which can hide it
from a bad data detection.
