# Configuration

To use PowSyBl Open Load Flow for all power flow computations, you have to configure the `load-flow` module in your configuration file:
```yaml
load-flow:
  default-impl-name: "OpenLoadFlow"
```

## Generic parameters

Generic parameters are documented in [PowSyBl Core](inv:powsyblcore:*:*#simulation/loadflow/configuration).

The next section details the parameters that are specific to PowSyBl Open LoadFlow.

## Specific parameters

### Automation

(param-lf-simulate-automation-systems)=
#### simulateAutomationSystems
Allows to simulate automation systems that are modeled in the network. For the moment, the grid model only supports overload management systems.<br>
The default value is `false`.

### DC

(param-lf-dc-approximation-type)=
#### dcApproximationType
This parameter defines how resistance is neglected compared to inductance in DC approximation.
`dcApproximationType` can be one of:
- `IGNORE_R`: consider that r << x
- `IGNORE_G`: consider that g << b

The default value is `IGNORE_R`.

### Debug

(param-lf-always-update-network)=
#### alwaysUpdateNetwork
Update the IIDM network state even in case of non-convergence.<br>
The default value is `false`.

(param-lf-debug-dir)=
#### debugDir
Allows to dump debug files to a specific directory.<br>
The default value is undefined (`null`), disabling any debug files writing.

### FastRestart

(param-lf-actionable-switches-ids)=
#### actionableSwitchesIds
This parameter list is used if [`networkCachedEnabled`](#networkcacheenabled) is activated. It defines a list of switches that might be modified (as an array, or as a comma or semicolon separated string). When one of the switches changes its status (open/close) and a load flow is run just after, the cache will be used to a faster resolution. Note that in the implementation, all the switches of that list will be considered as retained, leading to a size increase of the Jacobian matrix. The list should have a reasonable size, otherwise the simulation without cache use should be preferred.

(param-lf-actionable-transformers-ids)=
#### actionableTransformersIds
This parameter is used to define the list of actionable transformer ids for a fast restart with tap position changes.

The default value is an empty list.

(param-lf-network-cache-enabled)=
#### networkCacheEnabled
This parameter is used to run fast simulations by applying incremental modifications on the network directly to the Open Load Flow internal modeling.
The cache mode allows faster runs when modifications on the network are light.
Not all modifications types are supported yet, currently supported modifications are:
- target voltage modification
- switch open/close status modification. The switches to be modified must be configured via the [`actionableSwitchesIds`](#actionableswitchesids) property (as an array, or as a comma or semicolon separated string).

The default value is `false`.

(param-lf-network-variant-pool-size)=
#### networkVariantPoolSize
This parameter is used by the DC sensitivity analysis if [`networkCacheEnabled`](#networkcacheenabled) is activated. When the cache is built with topological actions (switch or terminals connection actions), Open Load Flow needs a temporary network variant, cloned from the working variant, to keep the elements that may be reconnected. Instead of creating and removing a variant on each computation, those temporary variants are taken from a pool, created on first use for each network, and given back to the pool when the corresponding cache entry is evicted. This parameter defines the number of temporary variants of that pool. It must be strictly positive and should be at least the number of cache entries that may be simultaneously alive for a same network (for instance the number of concurrent computations), otherwise an exception is thrown when the pool is exhausted.<br>
The default value is `20`.

(param-lf-network-cache-scope)=
#### networkCacheScope
This parameter is used if [`networkCacheEnabled`](#networkcacheenabled) is activated. By default, the cache holds a single entry per network and working variant. This parameter allows to partition the cache: entries are then looked up by network, working variant and scope, so several independent cache entries can coexist for a same network and variant. This is mandatory when running concurrent computations on a same network and variant, each thread having to use its own scope, otherwise they would share a single entry, hence a single mutable internal network.<br>
The default value is undefined (`null`), meaning a single entry per network and variant.

### GeneratorVoltageControl

(param-lf-disable-inconsistent-voltage-controls)=
#### disableInconsistentVoltageControls
If multiple generators (or batteries, or VSC converters, or static VAR compensators) are connected to the same bus but either control different buses,
either have different target voltages, then their voltage control is disabled if `disableInconsistentVoltageControl` is set to `true`. If the parameter is
set to `false`, then only the control of the first generator is kept and applied to all the other generators.<br>
The default value is `false`.

(param-lf-disable-voltage-control-of-generators-outside-active-power-limits)=
#### disableVoltageControlOfGeneratorsOutsideActivePowerLimits
Disables voltage control for generators with `targetP` outside the interval [`minP`, `maxP`].<br>
The default value is `false`.

(param-lf-extrapolate-reactive-limits)=
#### extrapolateReactiveLimits
When PowSyBl Core [`useReactiveLimits`](inv:powsyblcore:*:*:#param-lf-use-reactive-limits) LoadFlow Parameter is set to `true`, this parameter is used for equipment with reactive limits defined by reactive capability curves. If the target P value is outside the reactive
capability curve limits (if it is below lowest P value or above highest P value), the behavior depends on the parameter `extrapolateReactiveLimit` :
- If set to `false`: reactive limits at the given target P are defined by the min Q and max Q at the limit of active power of the capability curve.
- If set to `true`: reactive limits at the given target P are defined by the extrapolation of the reactive limits slope of the reactive capability curve
  (e.g. if the reactive limits decrease when active power decreases, the reactive limits will continue decreasing at the same rate below the minimal active power of the reactive capability curve)

The default value is `false`.

(param-lf-fictitious-generator-voltage-control-check-mode)=
#### fictitiousGeneratorVoltageControlCheckMode
Specifies the active power checks exemption for fictitious generators voltage control.

PowSyBl Open LoadFlow performs these checks on generators:
- if `targetP` equals zero, voltage control is disabled.
- if parameter [`disableVoltageControlOfGeneratorsOutsideActivePowerLimits`](#disablevoltagecontrolofgeneratorsoutsideactivepowerlimits)
  is enabled, a generator with a `targetP` lower than `minP` or greater than `maxP`, voltage control is disabled.

The `fictitiousGeneratorVoltageControlCheckMode` option controls whether the above checks must be performed for fictitious generators:
- use mode `FORCED` for an exemption of the two previous checks for fictitious generators.
- Use mode `NORMAL` for no exemption at all, i.e. fictitious generators are processed identically to real generators.

The default mode is `FORCED`.

(param-lf-force-target-q-in-reactive-limits)=
#### forceTargetQInReactiveLimits
When PowSyBl Core [`useReactiveLimits`](inv:powsyblcore:*:*:#param-lf-use-reactive-limits) LoadFlow Parameter is set to `true`, this parameter is used to prioritize the reactive power limits over the input target Q when target Q is
outside these limits. If set to `true`, if any generator has a target Q which is outside its reactive power limits (for its given target P), then its target Q
is overridden by the value of the exceeded limit (minQ or maxQ).<br>
The default value is `false`.

(param-lf-reactive-limits-max-pq-pv-switch)=
#### reactiveLimitsMaxPqPvSwitch
When PowSyBl Core [`useReactiveLimits`](inv:powsyblcore:*:*:#param-lf-use-reactive-limits) LoadFlow Parameter is set to `true`, this parameter is used to limit the number of times an equipment performing voltage control
is switching from PQ to PV type. After this number of PQ/PV type switch, the equipment will not change PV/PQ type anymore.<br>
The default value is `3` and it must be greater or equal to `0`.

(param-lf-reactive-power-dispatch-mode)=
#### reactivePowerDispatchMode
This parameter defines how reactive power is split among network elements with controls (voltage or reactive power).
It tries to divide reactive power among network elements in the order described below.
`reactivePowerDispatchMode` can be one of:
- `Q_EQUAL_PROPORTION`
    1. If all concerned network elements are generators having pre-defined reactive keys via the [Coordinated Reactive Control extension](inv:powsyblcore:*:*:#coordinated-reactive-control-extension), then it splits `Q` proportional to reactive keys
    2. If they don't, but they have plausible reactive limits, split proportionally to the maximum reactive power range (see [`reactiveRangeCheckMode`](#reactiverangecheckmode) parameter for definition)
    3. If they don't, split `Q` equally
- `K_EQUAL_PROPORTION`
    1. If network elements have plausible reactive limits, split `Q` proportionally to `k`, where `k` is defined by
       $ k = \frac{2 qToDispatch - qmax1 - qmin1 - qmax2 - qmin2 - ...}{qmax1 - qmin1 + qmax2 - qmin2 + ...} $
    2. If they don't, split `Q` equally

The default value is `Q_EQUAL_PROPORTION`.

(param-lf-reactive-range-check-mode)=
#### reactiveRangeCheckMode
Open Load Flow discards voltage control for network elements with a too small reactive power range, because in practice a too
small reactive power ranger means limited to zero voltage control capability. The involved network element types are:
- Generators
- Batteries
- Voltage Source Converters
- The optional generation part of a Boundary Line
- Static VAR compensators

For a given active power output, the reactive power range is defined as $MaxQ - MinQ$ (always a positive value).<br>
The *maximum* and *minimum* reactive range of a network element is:
- for network elements without reactive limits: infinity
- for network elements with reactive limits defined by a pair of [min/max values](inv:powsyblcore:*:*:#min-max-reactive-limits), both minimum and maximum reactive range are equal to $MaxQ - MinQ$
- for network elements with reactive limits defined by a [reactive capability curve](inv:powsyblcore:*:*:#reactive-capability-curve), the minimum (resp. maximum) reactive range is obtained by finding the curve point having the minimum (resp. maximum) $MaxQ - MinQ$.
- In the case of Static VAR compensators, the reactive power range is derived from maximum and minimum susceptance assuming nominal voltage: $(B_{\text{max}} - B_{\text{min}}) \cdot \text{nominalV}^2$

The `reactiveRangeCheckMode` parameter defines how network elements reactive power range is to be tested. If the test does not pass,
meaning the reactive power range is too small, then the voltage control is disabled:
- `MIN_MAX` mode tests if the minimum reactive range is not `0 MVAr` and if the maximum reactive range is above `1 MVAr`.
- `MAX` mode tests if the maximum reactive range is above `1 MVAr`.
- `TARGET_P` tests if the reactive range at $TargetP$ is above `1 MVAr`.

The default value is `MAX`.

(param-lf-svc-voltageM-monitoring)=
#### svcVoltageMonitoring
Whether simulation of static VAR compensators voltage monitoring should be enabled.<br>
The default value is `true`.

(param-lf-voltage-per-reactiveP-powerC-control)=
#### voltagePerReactivePowerControl
Whether simulation of static VAR compensators with voltage control enabled and a slope defined should be enabled
(See [voltage per reactive power control extension](inv:powsyblcore:*:*:#voltage-per-reactive-power-control-extension)).<br>
The default value is `false`.

(param-lf-voltage-remote-control)=
#### voltageRemoteControl
The `voltageRemoteControl` parameter defines if the remote control for voltage controllers has to be modeled.
If set to false, any existing voltage remote control is converted to a local control, using the generator's _equivalentLocalTargetV_ if available,
or rescaling the target voltage according to the nominal voltage ratio between the remote regulated bus and the equipment terminal bus.<br>
The default value is `true`.

(param-lf-voltage-remote-control-robust-mode)=
#### voltageRemoteControlRobustMode
When set to true, the algorithm for remote voltage control is more robust to inconsistent voltage targets that might otherwise cause unrealistic
voltage exceptions and cause a loadflow failure. The control of unrealistic voltage is performed after the reactive limit outerloop.
In addition, groups with unrealistic voltage when entering the reactive limit outerloop, but that do not exceed their reactive diagram
are moved PQ and their reactive injection is set to targetQ. With this parameter set to `true` it is in general possible to set the
[`minRealisticVoltage`](#minrealisticvoltage) and [`maxRealisticVoltage`](#maxrealisticvoltage) values to 0.8 p.u. and 1.2 p.u.

Note that when this option is set to true, instead of failing with an unrealistic voltage at a controller bus, the load flow
may produce a solution where a voltage controlled bus does not reach the target voltage, while voltage controllers still
have reactive power margin available.<br>
The default value is `true`.

### HVDC

(param-lf-startW-with-frozen-ac-emulation)=
#### startWithFrozenACEmulation
If `true`, simulation starts with HVDC links configured in AC emulation frozen at their previous active set point
defined by the angles at the HVDC extremities, if defined in the input network. If a solution is found then the simulator
continues with the HVDC set to AC emulation mode. Otherwise, the simulation fails.

If `false`, simulation allows HVDC lines to immediately adapt to the new angles.

The value 'true' is typically used to use a load flow to simulate an N-K contingency after a load flow has previously been run.

The default value is `false`. This parameter can be overridden by the security analysis parameter with same name.

### Model
(param-lf-ac-dc-network)=
#### acDcNetwork
Defines if the loadflow uses DC detailed equipment and computes an AC DC loadflow.

If `true`, the network supports DC detailed equipments, and the loadflow is computed on the whole connected network,
AC and DC sides in the same Jacobian matrix. Currently, the number of synchronous components and DC components is not restricted, except if the `AreaInterchangeControl` outer loop is used.
In this case, a connected component shall contain only one synchronous component, but the number of embedded DC components is not restricted.


If `false`, the loadflow is the classic one, without DC detailed components.

The default value is `false`.

```{note}
With AC-DC network load flow, the following parameters are restricted:
- Generic parameters
  - `dc`: must be set to false.
  - `voltageInitMode` cannot be set to `DC_VALUES`.
  - `componentMode` cannot be set to `MAIN_SYNCHRONOUS`.
- Specific parameters
  - `voltageInitModeOverride` must be set to `NONE`.
  - `acSolverType` must be set to `NEWTON_RAPHSON`.
  - `areaInterchangeControl` must be set to false if a DC component connects two synchronous component.

Moreover, network with the following characteristics are not supported:
- A network containing detailed AC/DC converters with two AC terminals
- A network containing detailed LCC converters

If any of these cases occurs, an exception describing the problem is thrown.
```

(param-lf-allow-non-linear-shunt-zero-section)=
#### allowNonLinearShuntZeroSection
In IIDM model, [Non-Linear Shunt Compensators](inv:powsyblcore:*:*:#shunt-compensator) have an implicit section zero representing the disconnection of the shunt compensator.

This parameter defines whether the implicit section number zero for Non-Linear Shunt Compensators is allowed or not.

If set to `true`, Non-Linear Shunt Compensators can use the implicit section zero.

If set to `false`:
- an input network containing a Non-Linear Shunt Compensator with a zero `sectionCount` results in an exception being thrown.
- voltage regulation by Non-Linear Shunt Compensators will never make use of the section zero, i.e. `solvedSectionCount` will never be zero.
  To model disconnection, a section with B and G set to zero must be explicitly modeled in the table.

The default value is `true`.

(param-lf-asymmetrical)=
#### asymmetrical
Allows to run asymmetrical calculations.<br>
The default value is `false`.

(param-lf-generators-with-zero-mw-target-are-not-started)=
#### generatorsWithZeroMwTargetAreNotStarted
Defines if a generator must be considered as not started when its `targetP` is zero.

When set to `true` (default):
- If the absolute value of `targetP` is zero, the generator is excluded from slack distribution.
- If the absolute value of `targetP` is zero and `minP` is above zero, voltage control is disabled.

When set to `false`:
- Even if `targetP` is zero, the generator may participate in slack distribution.
- Even if `targetP` is zero and `minP` is above zero, voltage control may happen
  (unless option [`disableVoltageControlOfGeneratorsOutsideActivePowerLimits`](#disablevoltagecontrolofgeneratorsoutsideactivepowerlimits) is enabled).

The default value is `true`.

(param-lf-line-per-unit-mode)=
#### linePerUnitMode
This parameter defines how lines ending in different nominal voltages at both sides are per unit-ed.
`linePerUnitMode` can be one of:
- `IMPEDANCE`: handle difference in nominal voltage via impedance correction
- `RATIO`: handle difference in nominal voltage by introducing a ratio

The default value is `IMPEDANCE`.

(param-lf-low-impedance-branch-mode)=
#### lowImpedanceBranchMode
The `lowImpedanceBranchMode` parameter defines how to deal with low impedance branches
(when $Z$ is less than the per-unit [`lowImpedanceThreshold`](#lowimpedancethreshold)).
Possible values are:
- Use `REPLACE_BY_ZERO_IMPEDANCE_LINE` if you want to consider low impedance branches as zero impedance branches.
- Use `REPLACE_BY_MIN_IMPEDANCE_LINE` if you want to consider low impedance branches with a value equal to the `lowImpedanceThreshold`.

The default value is `REPLACE_BY_ZERO_IMPEDANCE_LINE`.

(param-lf-low-impedance-threshold)=
#### lowImpedanceThreshold
The `lowImpedanceThreshold` parameter defines in per-unit the threshold used to identify
low impedance branches (when $Z$ is less than the `lowImpedanceThreshold` per-unit threshold).<br>
The default value is $10^{-8}$ and it must be greater than `0`.

(param-lf-use-load-model)=
#### useLoadModel
When set to `true`, this parameter enables the modeling of the `ZIP` or `EXPONENTIAL` response characteristic of a [Load](inv:powsyblcore:*:*:#load).<br>
The default value is `false`.

### NewtonKrylov

(param-lf-max-newton-krylov-iterations)=
#### maxNewtonKrylovIterations
Only applies if [`acSolverType`](#acsolvertype) is `NEWTON_KRYLOV`.
Maximum number of iterations for Newton-Raphson inner loop.
The default value is `100` and it must be greater or equal to `1`.

(param-lf-newton-krylov-line-search)=
#### newtonKrylovLineSearch
Only applies if [`acSolverType`](#acsolvertype) is `NEWTON_KRYLOV`.
Activates or deactivates line search for the Newton-Raphson Kinsol solver.<br>
The default value is `false`.

### NewtonRaphson

(param-lf-line-search-state-vector-scaling-max-iteration)=
#### lineSearchStateVectorScalingMaxIteration
Only applies:
- If [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON` and if [`stateVectorScalingMode`](#statevectorscalingmode) is `LINE_SEARCH`,
- Or if [`acSolverType`](#acsolvertype) is `FAST_DECOUPLED`.

Maximum iterations for a vector scaling when applying a line search strategy.<br>
The default value is `10` and it must be greater or equal to `1`.

(param-lf-line-search-state-vector-scaling-step-fold)=
#### lineSearchStateVectorScalingStepFold
Only applies:
- If [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON` and if [`stateVectorScalingMode`](#statevectorscalingmode) is `LINE_SEARCH`,
- Or if [`acSolverType`](#acsolvertype) is `FAST_DECOUPLED`.

At the iteration $i$ of vector scaling with the line search strategy, with this parameter having the value $s$ , the step size will be $ \mu  = \frac{1}{s^i}$ .<br>
The default value is `4/3 = 1.333` and it must be greater than `1`.

(param-lf-max-active-power-mismatch)=
#### maxActivePowerMismatch
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-max-angle-mismatch)=
#### maxAngleMismatch
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-max-newton-raphson-iterations)=
#### maxNewtonRaphsonIterations
Only applies if [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON` or `FAST_DECOUPLED`.
Maximum number of iterations for solver inner loop.<br>
The default value is `15` and it must be greater or equal to `1`.

(param-lf-max-ratio-mismatch)=
#### maxRatioMismatch
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-max-reactive-power-mismatch)=
#### maxReactivePowerMismatch
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-max-susceptance-mismatch)=
#### maxSusceptanceMismatch
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-max-voltage-change-state-vector-scaling-max-dphi)=
#### maxVoltageChangeStateVectorScalingMaxDphi
Only applies:
- If [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON` and if [`stateVectorScalingMode`](#statevectorscalingmode) is `MAX_VOLTAGE_CHANGE`,
- Or if [`acSolverType`](#acsolvertype) is `FAST_DECOUPLED`.

Maximum angle for a voltage change.<br>
The default value is `0.174533 radians` (`10°`) and it must be greater than `0`.

(param-lf-max-voltage-change-state-vector-scaling-max-dv)=
#### maxVoltageChangeStateVectorScalingMaxDv
Only applies:
- If [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON` and if [`stateVectorScalingMode`](#statevectorscalingmode) is `MAX_VOLTAGE_CHANGE`,
- Or if [`acSolverType`](#acsolvertype) is `FAST_DECOUPLED`.

Maximum amplitude p.u. for a voltage change.<br>
The default value is `0.1 p.u.` and it must be greater than `0`.

(param-lf-max-voltage-mismatch)=
#### maxVoltageMismatch
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-newton-raphson-conv-eps-per-eq)=
#### newtonRaphsonConvEpsPerEq
See [`newtonRaphsonStoppingCriteriaType`](#newtonraphsonstoppingcriteriatype).

(param-lf-newton-raphson-stopping-criteria-type)=
#### newtonRaphsonStoppingCriteriaType
Stopping criteria used for Newton-Raphson and Fast-Decoupled algorithms.
- `UNIFORM_CRITERIA`: stop when quadratic norm of all mismatches vector is below quadratic norm of mismatches of value `newtonRaphsonConvEpsPerEq`. This criteria is defined by the following formula (for $n$ equations):

$$\sqrt {mismatch_1^2 + mismatch_2^2 + ... + mismatch_n^2} < \sqrt{n * newtonRaphsonConvEpsPerEq^2}$$

`newtonRaphsonConvEpsPerEq` defines the corresponding threshold for all equation types, in per-unit. The default value is $10^{-4} \text{p.u.}$ and must be greater than 0.
- `PER_EQUATION_TYPE_CRITERIA`: stop when equation mismatches are below equation type specific thresholds:
    - `maxActivePowerMismatch`: Defines the threshold for active power equations, in MW. The default value is $10^{-2} \text{MW}$ and it must be greater than 0.
    - `maxReactivePowerMismatch`: Defines the threshold for reactive power equations, in MVAr. The default value is $10^{-2} \text{MVAr}$ and it must be greater than 0.
    - `maxVoltageMismatch`: Defines the threshold for voltage equations, in per-unit. The default value is $10^{-4} \text{p.u.}$ and it must be greater than 0.
    - `maxAngleMismatch`: Defines the threshold for angle equations, in radians. The default value is $10^{-5} \text{rad}$ and it must be greater than 0.
    - `maxRatioMismatch`: Defines the threshold for ratio equations, unitless. The default value is $10^{-5}$ and it must be greater than 0.
    - `maxSusceptanceMismatch`: Defines the threshold for susceptance equations, in per-unit. The default value is $10^{-4} \text{p.u.}$ and it must be greater than 0.

The default value is `UNIFORM_CRITERIA`.

(param-lf-state-vector-scaling-mode)=
#### stateVectorScalingMode
Only applies if [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON`.
This parameter 'slows down' the Newton-Raphson by scaling the state vector between iterations. Can help convergence in some cases.
- `NONE`: no scaling is made
- `LINE_SEARCH`: applies a line search strategy
- `MAX_VOLTAGE_CHANGE`: scale by limiting voltage updates to a maximum amplitude p.u. and a maximum angle.

The default value is `NONE`.

### OuterLoops

(param-lf-max-outer-loop-iterations)=
#### maxOuterLoopIterations
Maximum number of iterations for the AC solver outer loop.<br>
The default value is `20` and it must be greater or equal to `1`.

(param-lf-incremental-control-interaction-scope)=
#### incrementalControlInteractionScope
Interactions between controllers accounted for by the incremental outer loops when deciding controller moves
(see [combined influence of controllers](../detailed_models_description/outerloops.md#combined-influence-of-controllers)),
for phase shifters in active power control mode ([`phaseShifterControlMode`](#phaseshiftercontrolmode) set to `INCREMENTAL`, or DC load flow),
shunt compensators ([`shuntVoltageControlMode`](#shuntvoltagecontrolmode) set to `INCREMENTAL_VOLTAGE_CONTROL`)
and transformer voltage control ([`transformerVoltageControlMode`](#transformervoltagecontrolmode) set to `INCREMENTAL_VOLTAGE_CONTROL`):
- `ALL_CONTROLLED_ELEMENTS`: the moves decided in an outer loop iteration are predicted on all the controlled elements of the outer loop,
  and a move is accepted only if it reduces the mismatches exceeding the deadbands of all of them. Controllers of nearby controlled
  elements do not overshoot their targets together, but a controller may not reach its own target if this would worsen another
  controlled element.
- `SAME_CONTROLLED_ELEMENT`: a move is only evaluated on its own controlled element, accounting only for the moves of the other
  controllers of the same controlled element. Each controller tries to reach its own target, but controllers of nearby controlled
  elements may overshoot their targets together and oscillate.

The default value is `ALL_CONTROLLED_ELEMENTS`.

(param-lf-outer-loop-names)=
#### outerLoopNames

```{note}
This is an advanced parameter.
Unless you have specific needs, use the default outer loop order built-in PowSyBl Open Load Flow.
```

This parameter allows to configure both the list of outer loops that can be executed and their explicit execution order.
Each outer loop name specified in the list must be unique and match the `NAME` attribute of the respective outer loop.

By default, this parameter is set to `null`, and the activated outer loops are executed in a default order
(as defined in `DefaultAcOuterLoopConfig` for AC Load Flow and `DefaultDcOuterLoopConfig` for DC Load Flow).

Here an example with slack distribution and reactive limits consideration, in AC Load Flow, when `outerLoopNames` is **not** used:
- the creation of the `DistributedSlack` *outerloop* is driven by the parameter [`distributedSlack`](inv:powsyblcore:*:*:#param-lf-distributed-slack) *parameter*.
- the creation of the `ReactiveLimits` *outerloop* is driven by the parameter [`useReactiveLimits`](inv:powsyblcore:*:*:#param-lf-use-reactive-limits) *parameter*.
- PowSyBl Open Load Flow default order is to run the `DistributedSlack` outerloop first, and then the `ReactiveLimits` outerloop.

Continuing this example, the outer loops creation and execution order can be modified by setting `outerLoopNames` to
value `['ReactiveLimits', 'DistributedSlack']`, in this case PowSyBl Open Load Flow will the `ReactiveLimits` outerloop first,
and then the `DistributedSlack` outerloop.

For AC load flow the supported outer loop names, their default execution order, and their corresponding high-level parameter, are:
1. `DistributedSlack` / `AreaInterchangeControl` (parameters: [`distributedSlack`](inv:powsyblcore:*:*:#param-lf-distributed-slack) / [`areaInterchangeControl`](#areainterchangecontrol))
2. `HvdcAcEmulationLimits` (parameter: [`hvdcAcEmulation`](inv:powsyblcore:*:*:#param-lf-hvdc-ac-emulation))
3. `AcDcConverterPowerLimits` (parameter: [`useActiveLimits`](#useactivelimits))
4. `SecondaryVoltageControl` (parameter: [`secondaryVoltageControl`](#secondaryvoltagecontrol))
5. `VoltageMonitoring` (parameter: [`svcVoltageMonitoring`](#svcvoltagemonitoring))
6. `ReactiveLimits` (parameter: [`useReactiveLimits`](inv:powsyblcore:*:*:#param-lf-use-reactive-limits))
7. `PhaseControl` / `IncrementalPhaseControl` (parameters: [`phaseShifterRegulationOn`](inv:powsyblcore:*:*:#param-lf-phase-shifter-regulation-on) and [`phaseShifterControlMode`](#phaseshiftercontrolmode))
8. `SimpleTransformerVoltageControl` / `TransformerVoltageControl` / `IncrementalTransformerVoltageControl` (parameters: [`transformerVoltageControlOn`](inv:powsyblcore:*:*:#param-lf-transformer-voltage-control-on) and [`transformerVoltageControlMode`](#transformervoltagecontrolmode))
9. `IncrementalTransformerReactivePowerControl` (parameter: [`transformerReactivePowerControl`](#transformerreactivepowercontrol))
10. `ShuntVoltageControl` / `IncrementalShuntVoltageControl` (parameters: [`shuntCompensatorVoltageControlOn`](inv:powsyblcore:*:*:#param-lf-shunt-compensator-voltage-control-on) and [`shuntVoltageControlMode`](#shuntvoltagecontrolmode))
11. `AutomationSystem` (parameter: [`simulateAutomationSystems`](#simulateautomationsystems))

And for DC load flow:
1. `HvdcAcEmulationLimits` (parameter: [`hvdcAcEmulation`](inv:powsyblcore:*:*:#param-lf-hvdc-ac-emulation))
2. `IncrementalPhaseControl` (parameter: [`phaseShifterRegulationOn`](inv:powsyblcore:*:*:#param-lf-phase-shifter-regulation-on))
3. `AreaInterchangeControl` (parameter: [`areaInterchangeControl`](#areainterchangecontrol))

### PhaseControl

(param-lf-phase-shifter-control-mode)=
#### phaseShifterControlMode
- `CONTINUOUS_WITH_DISCRETISATION`: phase shifter control is solved by the AC solver inner-loop.
- `INCREMENTAL`: phase shifter control is solved in the outer-loop

The default value is `CONTINUOUS_WITH_DISCRETISATION`.

### ReactivePowerControl

(param-lf-generator-reactive-power-remote-control)=
#### generatorReactivePowerRemoteControl
Whether simulation of generators reactive power remote control should be enabled
(See [remote reactive power control](inv:powsyblcore:*:*:#remote-reactive-power-control-extension)).<br>
The default value is `false`.

(param-lf-transformer-reactive-power-control)=
#### transformerReactivePowerControl
This parameter enables the reactive power control of transformer through a dedicated incremental reactive power control outer loop.<br>
The default value is `false`.

### ReferenceBus
(param-lf-reference-bus-selection-mode)=
#### referenceBusSelectionMode
The reference bus is the bus where the angle is equal to zero. There are several mode of selection:
- `FIRST_SLACK`: the angle reference bus is selected as the first slack bus among potentially multiple slacks (in case [`maxSlackBusCount`](#maxslackbuscount) > 1).
- `GENERATOR_REFERENCE_PRIORITY`: the angle reference bus is selected from generator reference priorities defined via the [Reference Priority extension](inv:powsyblcore:*:*:#reference-priorities-extension).

The default value is `FIRST_SLACK`.

(param-lf-write-reference-terminals)=
#### writeReferenceTerminals
This parameter allows to write to the IIDM network the [Reference Terminals extension](inv:powsyblcore:*:*:#reference-terminals-extension)
containing the generator terminals used as angle reference in the load flow calculation.
There is one Terminal created/added in the extension for each calculated Synchronous Component.
Works only when [`referenceBusSelectionMode`](#referencebusselectionmode) is set to `GENERATOR_REFERENCE_PRIORITY`.

### Reporting
(param-lf-reported-features)=
#### reportedFeatures
This parameter allows to define a set of features which should generate additional reports (as an array, or as a comma or semicolon separated string).

This parameter can be used to request details about data inconsistency at network loading through the value :
- `NETWORK_LOADING`: currently, this feature adds information at network loading step, about generators that are discarded from voltage control or active power control

This parameter can also be used to request AC solver iterations report (if [`acSolverType`](#acsolvertype) is `NEWTON_RAPHSON` or `FAST_DECOUPLED`) :
- `NEWTON_RAPHSON_LOAD_FLOW`: report AC solver iteration log for load flow calculations.
- `NEWTON_RAPHSON_SECURITY_ANALYSIS`: report AC solver iteration log for security analysis calculations.
- `NEWTON_RAPHSON_SENSITIVITY_ANALYSIS`: report AC solver iteration log for sensitivity analysis calculations.

AC solver iterations report consist in reporting:
- the involved synchronous component
- the involved AC solver outer loop iteration
- for each AC solver inner loop iteration:
    - maximum active power mismatch, the related bus ID with current solved voltage magnitude and angle.
    - maximum reactive power mismatch, the related bus ID with current solved voltage magnitude and angle.
    - maximum voltage control mismatch, the related bus ID with current solved voltage magnitude and angle.
    - the norm of the mismatch vector

The default value is an empty set of features to report.

### ShuntVoltageControl

(param-lf-incremental-shunt-control-outer-loop-max-section-shift)=
#### incrementalShuntControlOuterLoopMaxSectionShift
Maximum number of section position change during a single iteration of the incremental shunt voltage control outer loop.
Applies when [`shuntVoltageControlMode`](#shuntvoltagecontrolmode) is set to `INCREMENTAL_VOLTAGE_CONTROL` and when
PowSyBl Core [`shuntCompensatorVoltageControlOn`](inv:powsyblcore:*:*:#param-lf-shunt-compensator-voltage-control-on) LoadFlow Parameter is set to `true`.<br>
The default value is `3`.

(param-lf-shunt-voltage-control-mode)=
#### shuntVoltageControlMode
This parameter defines which kind of outer loops is used for the shunt voltage control. We have two kinds of outer loops:
- `WITH_GENERATOR_VOLTAGE_CONTROL` means that a continuous voltage control is performed in the same time as the generator voltage control.
  Susceptance is finally rounded to the closest section for shunt that are controlling voltage.
  The control deadband is not taken into account.
- `INCREMENTAL_VOLTAGE_CONTROL` means that an incremental voltage control is used.
  Susceptance always corresponds to a section. Section changes using sensitivity computations. The control deadband is taken into account.
  This mode can be further configured with parameter [`incrementalShuntControlOuterLoopMaxSectionShift`](#incrementalshuntcontrolouterloopmaxsectionshift)

The default value is `WITH_GENERATOR_VOLTAGE_CONTROL`.

### SlackDistribution

(param-lf-area-interchange-control)=
#### areaInterchangeControl
The `areaInterchangeControl` parameter defines if the [area interchange control](../detailed_models_description/outerloops.md#area-interchange-control) outer loop is enabled.
If set to `true`, the area interchange control outer loop will be used instead of the slack distribution outer loop.<br>
The default value is `false`.

(param-lf-area-interchange-control-area-type)=
#### areaInterchangeControlAreaType
Defines the `areaType` of the areas on which the [area interchange control](../detailed_models_description/outerloops.md#area-interchange-control) is applied.
Only the areas of the input network that have this type will be considered.<br>
The default value is `ControlArea`.

(param-lf-area-interchange-p-max-mismatch)=
#### areaInterchangePMaxMismatch
Defines the maximum interchange mismatch tolerance for [area interchange control](../detailed_models_description/outerloops.md#area-interchange-control).
The default value is `2 MW` and it must be greater than `0 MW`.

(param-lf-load-power-factor-constant)=
#### loadPowerFactorConstant
The `loadPowerFactorConstant ` property is an optional boolean property. This property is used in the outer loop that distributes slack on loads if:
- the PowSyBl Core [`distributedSlack`](inv:powsyblcore:*:*:#param-lf-distributed-slack) LoadFlow Parameter is set to `true`
- the PowSyBl Core [`balanceType`](inv:powsyblcore:*:*:#param-lf-balance-type) property is set to `PROPORTIONAL_TO_LOAD` or `PROPORTIONAL_TO_CONFORM_LOAD`.

The default value is `false`.

If prerequisites fulfilled and `loadPowerFactorConstant` property is set to `true`, the distributed slack outer loop adjusts the load P value and adjusts also the load Q value in order to maintain the power factor as a constant value.
At the end of the load flow calculation, $P$ and $Q$ at loads terminals are both updated. Note that the power factor of a load is given by this equation:

$$
Power Factor = {\frac {P} {\sqrt {P^2+{Q^2}}}}
$$

Maintaining the power factor constant from an updated active power $P^‎\prime$ means we have to isolate $Q^‎\prime$ in this equation :

$$
{\frac {P} {\sqrt {P^2+{Q^2}}}}={\frac {P^‎\prime} {\sqrt {P^‎\prime^2+{Q^‎\prime^2}}}}
$$

Finally, a simple rule of three is implemented in the outer loop:

$$
Q^\prime={\frac {Q P^\prime} {P}}
$$

If `balanceType` equals to `PROPORTIONAL_TO_LOAD`, the power factor remains constant scaling the global $P0$ and $Q0$ of the load.
If `balanceType` equals to `PROPORTIONAL_TO_CONFORM_LOAD`, the power factor remains constant scaling only the variable parts. Thus, we fully rely on [load detail extension](inv:powsyblcore:*:*:#load-detail-extension).

In both cases, slack is not distributed to fictitious loads. A load can be fictitious by setting its boolean attribute `isFictitious` or by having a `loadType` equal to `LoadType.FICTITIOUS`.

The default value for `loadPowerFactorConstant` property is `false`.

(param-lf-max-slack-bus-count)=
#### maxSlackBusCount
Number of slack buses to be selected. Setting a value above 1 can help convergence on very large networks with large initial imbalances,
where it might be difficult to find a single slack with sufficient branches connected and able to absorb or evacuate the slack power.<br>
The default value is `1`.

(param-lf-most-meshed-slack-bus-selector-max-nominal-voltage-percentile)=
#### mostMeshedSlackBusSelectorMaxNominalVoltagePercentile
This option is used when [`slackBusSelectionMode`](#slackbusselectionmode) is set to `MOST_MESHED`. It sets the maximum nominal voltage percentile.<br>
The default value is `95` and it must be inside the interval [`0`, `100`].

(param-lf-plausible-active-power-limit)=
#### plausibleActivePowerLimit
The `plausibleActivePowerLimit` parameter defines a maximal active power limit for generators to be considered as participating elements for:
- slack distribution (if PowSyBl Core [`balanceType`](inv:powsyblcore:*:*:#param-lf-balance-type) property equals to any of the `PROPORTIONAL_TO_GENERATION_<any>` types)
- slack selection (if [`slackBusSelectionMode`](#slackbusselectionmode) equals to `LARGEST_GENERATOR`)

The default value is $10000 MW$.

```{note}
In versions 1.16.0 and before the default value was $5000 MW$.
```

(param-lf-slack-bus-country-filter)=
#### slackBusCountryFilter
The `slackBusCountryFilter` defines a list of countries where slack bus should be selected (as an array, or as a comma or semicolon separated string).<br>
Countries are specified by their alpha-2 code (e.g. `FR`, `BE`, `DE`, ...).<br>
The default value is an empty list (any country can be used for slack bus selection).

(param-lf-slack-bus-p-max-mismatch)=
#### slackBusPMaxMismatch
When slack distribution is enabled (PowSyBl Core [`distributedSlack`](inv:powsyblcore:*:*:#param-lf-distributed-slack) LoadFlow Parameter is set to `true`),
this is the threshold below which slack power is considered to be distributed.<br>
The default value is `1 MW` and it must be greater or equal to `0 MW`.

(param-lf-slack-bus-selection-mode)=
#### slackBusSelectionMode
The `slackBusSelectionMode` parameter defines how to select the slack bus. The three options are available through the configuration file:
- `FIRST` if you want to choose the first bus of all the network buses.
- `NAME` if you want to choose a specific bus as the slack bus. In that case, the [`slackBusesIds`](#slackbusesids) property has to be filled.
- `MOST_MESHED` if you want to choose the most meshed bus among buses with the highest nominal voltage as the slack bus.
  This option is typically required for computation with several synchronous components.
- `LARGEST_GENERATOR` if you want to choose the bus with the highest total generation capacity as the slack bus.

The default value is `MOST_MESHED`.

Note that if you want to choose the slack buses that are defined inside the network with
a [slack terminal extension](inv:powsyblcore:*:*:#slack-terminal-extension),
you have to set the PowSyBl Core [`readSlackBus`](inv:powsyblcore:*:*:#param-lf-read-slack-bus) LoadFlow Parameter to `true`.
When `readSlackBus` is set to true, `slackBusSelectionMode` is still used and serves as a secondary selection criteria:
- for e.g. synchronous components where no slack terminal extension is present.
- for e.g. synchronous components where more than [`maxSlackBusCount`](#maxslackbuscount) slack terminal extensions are present.

(param-lf-slack-buses-ids)=
#### slackBusesIds
The `slackBusesIds` property is a required property if you choose `NAME` for property [`slackBusSelectionMode`](#slackbusselectionmode).
It defines a prioritized list of buses or voltage levels to be chosen for slack bus selection (as an array, or as a comma or semicolon separated string).<br>
The default value is an empty list.

(param-lf-slack-distribution-failure-behavior)=
#### slackDistributionFailureBehavior
This option defines the behavior in case the slack distribution fails. Available options are:
- `THROW` if you want an exception to be thrown in case of failure
- `FAIL` if you want the OuterLoopStatus to be `FAILED` in case of failure
- `LEAVE_ON_SLACK_BUS` if you want to leave the remaining slack on the slack bus
- `DISTRIBUTE_ON_REFERENCE_GENERATOR` if you want to put the slack on the reference generator, disregarding active power limits.
  There must be a reference generator defined, i.e. [`referenceBusSelectionMode`](#referencebusselectionmode) must be `GENERATOR_REFERENCE_PRIORITY` -
  otherwise this mode falls back to `FAIL` mode automatically.

The default value is `FAIL`.

```{note}
In versions 1.16.0 and before, the default value was `LEAVE_ON_SLACK_BUS`.
```

(param-lf-use-active-limits)=
#### useActiveLimits
Allows to ignore active power limits during calculations. Active power limits are mainly involved in slack distribution on generators and to enforce AC-DC converters limits.<br>
The default value is `true`.

### Solver

(param-lf-ac-solver-type)=
#### acSolverType
AC load flow solver engine. Currently, it can be one of:
- `NEWTON_RAPHSON` is the standard Newton-Raphson algorithm for load flow. Solves linear systems via Sparse LU decomposition (by [SuiteSparse](https://people.engr.tamu.edu/davis/suitesparse.html));
- `NEWTON_KRYLOV` is also the standard Newton-Raphson algorithm for load flow. Solves linear systems via Krylov subspace methods for indefinite non-symmetric matrices (by [Kinsol](https://computing.llnl.gov/projects/sundials/kinsol));
- `FAST_DECOUPLED` solves the load flow equation system decoupling angles from magnitudes and active from reactive power. For more information see [`Fast-Decoupled Algorithm`](../detailed_models_description/equations.md#fast-decoupled-algorithm).

The default value is `NEWTON_RAPHSON`.

### TransformerVoltageControl
(param-lf-generator-voltage-control-min-nominal-voltage)=
#### generatorVoltageControlMinNominalVoltage
This parameter is only used if the transformer voltage control is enabled and of mode `AFTER_GENERATOR_VOLTAGE_CONTROL`.
In this mode, at the first step of the outer loop, the transformers that controlled voltage are disabled, only generators
are participating to voltage control. At second step, generators controlling voltage at a controlled bus above
`generatorVoltageControlMinNominalVoltage` have their voltage control disabled. This parameter overrides an automatic
detection of the minimal nominal voltage based on an analysis of nominal voltages controlled by transformers. The default
value of this parameter is $-1$: with this value the parameter is ignored and the outer loop relies only on the automatic
detection.

(param-lf-incremental-transformer-ratio-tap-control-outer-loop-max-tap-shift)=
#### incrementalTransformerRatioTapControlOuterLoopMaxTapShift
Maximum number of tap position change during a single iteration of the incremental voltage and/or reactive power control outer loop.
Applies when [`transformerVoltageControlMode`](#transformervoltagecontrolmode) is set to `INCREMENTAL_VOLTAGE_CONTROL` and
[`transformerReactivePowerControl`](#transformerreactivepowercontrol) is enabled (`true`).<br>
The default value is `3`.

(param-lf-transformer-voltage-control-mode)=
#### transformerVoltageControlMode
This parameter defines which kind of outer loops is used for transformer voltage controls. We have three kinds of outer loops:
- `WITH_GENERATOR_VOLTAGE_CONTROL` means that a continuous voltage control is performed in the same time as the first generator voltage control outerloop.
  The final transformer $\rho$ is obtained by rounding to the closest tap position and is frozen for all future outerloops.
  The control deadband is not taken into account.
- `AFTER_GENERATOR_VOLTAGE_CONTROL` means that a continuous voltage control is performed after each generator voltage control outerloop. The final transformer $\rho$ is
  obtained by rounding to the closest tap position. The control deadband is taken into account. This mode can be further
  configured with parameters [`transformerVoltageControlUseInitialTapPosition`](#transformervoltagecontroluseinitialtapposition) and
  [`generatorVoltageControlMinNominalVoltage`](#generatorvoltagecontrolminnominalvoltage)
- `INCREMENTAL_VOLTAGE_CONTROL` means that an incremental voltage control is used. $\rho$ always corresponds to a tap position. Tap changes using sensitivity
  computations. The control deadband is taken into account. This mode can be further configured with parameter
  [`incrementalTransformerRatioTapControlOuterLoopMaxTapShift`](#incrementaltransformerratiotapcontrolouterloopmaxtapshift)

The default value is `INCREMENTAL_VOLTAGE_CONTROL`.

```{note}
For OpenLoadFlow 1.16.0 and before, the default value was `WITH_GENERATOR_VOLTAGE_CONTROL`.
```

(param-lf-transformer-voltage-control-use-initial-tap-position)=
#### transformerVoltageControlUseInitialTapPosition
This parameter is only used if the transformer voltage control is enabled and of mode `AFTER_GENERATOR_VOLTAGE_CONTROL`.
If this parameter is set to `true`, transformers of the same voltage control (meaning controlling the same bus) are merged
and the algorithm tries to maintain the initial difference between rhos. If the voltage at controlled bus is closed to the
target voltage at initial step of the outer loop, the algorithm blocks transformers at their initial tap positions.<br>
The default value of this parameter is `false`.

### VoltageControls
(param-lf-fix-voltage-targets)=
#### fixVoltageTargets
If true, runs a preprocessing algorithm to identify voltage control settings that may cause convergence issues and
removes them automatically from voltage control. This incompatibility is determined by estimating an indicator dv/dz (the
difference of target divided by an estimation of the impedance separating the buses). In some situations, in particular when
remote voltage control is activated, this could lead to a failure in the Newton-Raphson convergence.

Note that for small impedance values, the indicator value might be affected by the precision limit of double precision computation
and, while it always remains high in case of voltage target difference, its precise value may depend on the processor type
(for example i686 vs ARM).

```{note}
In situations where the network configuration can be modified (for example when preparing a forecast network configuration) a preferred 
solution is to identify problematic voltage settings using the `VoltageTargetChecker.findElementsToDiscardFromVoltageControl`
that can be run on a Network. This Java method returns the problematic voltage settings and the reason. Users can then use this result
to fix the network data.
```

The default value is `false`.

(param-lf-max-plausible-target-voltage)=
#### maxPlausibleTargetVoltage
Equipments with voltage regulation target voltage outside these per-unit thresholds
are considered suspect and are discarded from regulation prior to load flow resolution.<br>
The default values are `0.8` and `1.2` p.u. and they must be greater or equal to `0`.

(param-lf-max-realistic-voltage)=
#### maxRealisticVoltage
This parameter is used to identify if the AC Solver has converged to an unrealistic state.

If there is any bus in a voltage level, in p.u., higher than [`minNominalVoltageRealisticVoltageCheck`](#minnominalvoltagerealisticvoltagecheck),
with a computed voltage outside these per-unit thresholds, the component solution is deemed unrealistic and
its solution status is flagged as failed.

If [`voltageRemoteControlRobustMode`](#voltageremotecontrolrobustmode) is set to true, the check of unrealistic voltage is done after the
ReactiveLimits outerloop has been used. In addition, the ReactiveLimits outerloop uses these values as a
criteria to block PQ remote controller buses that have an unrealistic voltage and a reactive injection within
their reactive diagram.

The default values are `0.5` and `2.0` and they must be greater or equal to `0`.

(param-lf-min-nominal-voltage-realistic-voltage-check)=
#### minNominalVoltageRealisticVoltageCheck
This parameter defines the minimal nominal voltage, in kV, for which a bus outside
[`minRealisticVoltage`](#minrealisticvoltage) and [`maxRealisticVoltage`](#maxrealisticvoltage) will stop the simulation.

Unrealistic voltages -particularly in high-voltage substations- can trigger automated protections or other
hazardous phenomena, potentially causing significant impacts to the system. Steady-state simulation may not
accurately account for these effects. Therefore, results obtained under such conditions should be interpreted
with caution.

A configuration that offers both reliable simulation results and resilience to local observability issues could,
for example, use 0.8 and 1.2 p.u. for [`minRealisticVoltage`](#minrealisticvoltage) and [`maxRealisticVoltage`](#maxrealisticvoltage), respectively,
and 100 kV for `minNominalVoltageRealisticVoltageCheck`.

The default value is 0 kV.

(param-lf-min-nominal-voltage-target-voltage-check)=
#### minNominalVoltageTargetVoltageCheck
This parameter defines the minimal nominal voltage, in kV, for which the plausible voltage target checks are applied.

Above this voltage level, voltage targets that are, in p.u., outside
[`minPlausibleTargetVoltage`](#minplausibletargetvoltage) and [`maxPlausibleTargetVoltage`](#maxplausibletargetvoltage) are ignored.

The default value is `20 kV`. It must be greater or equal to `0 kV`.

(param-lf-min-plausible-target-voltage)=
#### minPlausibleTargetVoltage
Equipments with voltage regulation target voltage outside these per-unit thresholds
are considered suspect and are discarded from regulation prior to load flow resolution.<br>
The default values are `0.8` and `1.2` p.u. and they must be greater or equal to `0`.

(param-lf-min-realistic-voltage)=
#### minRealisticVoltage
This parameter is used to identify if the AC Solver has converged to an unrealistic state.

If there is any bus in a voltage level, in p.u., higher than [`minNominalVoltageRealisticVoltageCheck`](#minnominalvoltagerealisticvoltagecheck),
with a computed voltage outside these per-unit thresholds, the component solution is deemed unrealistic and
its solution status is flagged as failed.

If [`voltageRemoteControlRobustMode`](#voltageremotecontrolrobustmode) is set to true, the check of unrealistic voltage is done after the
ReactiveLimits outerloop has been used. In addition, the ReactiveLimits outerloop uses these values as a
criteria to block PQ remote controller buses that have an unrealistic voltage and a reactive injection within
their reactive diagram.

The default values are `0.5` and `2.0` and they must be greater or equal to `0`.

(param-lf-secondary-voltage-control)=
#### secondaryVoltageControl
Whether simulation of secondary voltage control should be enabled.<br>
Modeling of secondary voltage control has been designed to provide a fast, static, approximation of the equilibrium state of the generator reactive power
alignment process that controls the voltage of a remote pilot point.
This reactive power alignment process typically takes several minutes on the network.<br>
The default value is `false`.

Please note that the secondaryVoltageControl implementation has the following limitation:<br>
Generators that belongs to a secondary voltage control zone should be in local voltage control only.
If secondaryVoltageControl is set to `true`, generators that belongs to a secondary voltage control zone and that are configured
for remote voltage control are switched to local voltage control with an initial local target equals to remoteTarget / remoteNominalV * localNominalV.

(param-lf-voltage-target-priorities)=
#### voltageTargetPriorities
When multiple equipment regulate the same bus with different voltage targets,
this parameter enables configuring priority to resolve inconsistencies by aligning the voltage targets.
Priority is determined by equipment type order; the voltage target of the equipment type listed first takes precedence over those listed later.
By default, the order is `["VOLTAGE_SOURCE_CONVERTER", "GENERATOR", "TRANSFORMER", "SHUNT"]`.<br>
Note that `"GENERATOR"` indistinctively includes generators, batteries, static var compensators, and VSC HVDC converters.

If the user specifies only a sub-list of priorities, this sub-list is completed by the
order defined by default. Thus, if the user specifies only `["TRANSFORMER"]`,
it will be completed to `["TRANSFORMER", "VOLTAGE_SOURCE_CONVERTER", "GENERATOR", "SHUNT"]`.

### VoltageInit

(param-lf-voltage-init-mode-override)=
#### voltageInitModeOverride
Additional voltage init modes of PowSyBl Open Load Flow that are not present in
PowSyBl Core [`voltageInitMode`](inv:powsyblcore:*:*:#param-lf-voltage-init-mode) LoadFlow Parameter:
- `NONE`: no override
- `VOLTAGE_MAGNITUDE`: specific initializer to initialize voltages magnitudes $v$, leaving $\theta=0$. Proven useful for
  unusual input data with transformers rated voltages very far away from bus nominal voltages.
- `FULL_VOLTAGE`: voltages magnitudes $v$ initialized using `VOLTAGE_MAGNITUDE` initializer, $\theta$ initialized using a DC load flow.

The default value is `NONE`.

## Configuration file example
See below an extract of a config file that could help:

```yaml
open-loadflow-default-parameters:
  lowImpedanceBranchMode: REPLACE_BY_ZERO_IMPEDANCE_LINE
  slackDistributionFailureBehavior: FAIL
  voltageRemoteControl: false
  slackBusSelectionMode: NAME
  slackBusesIds: Bus3_0,Bus5_0
  loadPowerFactorConstant: true
```
