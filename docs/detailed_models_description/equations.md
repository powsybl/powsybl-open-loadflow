# Modeling and equations

## Grid modeling

Open Load Flow computes power flows from IIDM grid model in bus/view topology. From the view, a very simple network, composed
of only buses and branches is created. In the graph vision, we rely on a $\Pi$ model for branches (lines, transformers, boundary lines, etc.):

- $R$ and $X$ are respectively the real part (resistance) and the imaginary part (reactance) of the complex impedance ;
- $G_1$ and $G_2$ are the real parts (conductance) on respectively side 1 and side 2 of the branch ;
- $B_1$ and $B_2$ are the imaginary parts (susceptance) on respectively side 1 and side 2 of the branch ;
- $A_1$ is the angle shifting on side 1, before the series impedance. For classical branches, the default value is zero ;
- $\rho_1$ is the ratio of voltages between side 2 and side 1, before the series impedance. For classical branches, the default value is $1$.

As the $\Pi$ model is created from IIDM grid modeling that locates its ratio and phase tap changers in side 1, $A_2$ and $\rho_2$ are always
equal to zero and $1$. In case of a branch with voltage or phase control, the $\Pi$ model becomes an array. See below our model:

![Pi model](pi-model.svg){class="only-light"}
![Pi model](pi-model-dark-mode.svg){class="only-dark"}

### HVDC line

Open Load Flow also supports networks with HVDC lines (High Voltage Direct Current lines). An HVDC line is connected to the rest of the AC network through HVDC converter stations, that can be either LCC (Line-Commutated Converter) or VSC (Voltage-Source Converter).

### DC detailed model

Additionally, Open Load Flow supports AC-DC load flow formulation with detailed model of DC elements.  
There is no limitation on the number of synchronous components and DC components in a single connected component, except if specific load flow parameters are used (see [acDcNetwork parameter documentation](../loadflow/parameters.md#acdcnetwork))

(ac-flow-computing)=
## AC flows computing

AC flows computing in OpenLoadFLow relies on solving a system of non-linear squared equations, where the unknowns are voltage magnitude and phase angle at each bus of the network, implying that there are $2N$ unknowns where $N$ is the number of buses. There are two equations per network bus, resulting in $2N$ equations. The nature of these $2$ equations depends on the type of the bus:
- PQ-bus: active and reactive balance are fixed at the bus,
- PV-bus: active balance and voltage magnitude are fixed at the bus.

Moreover, at the slack bus, the active balance equation is removed and replaced by an equation fixing the voltage phase angle at 0.

Let $v_i$ be the unknown voltage magnitude at bus $i$. Let $\phi_i$ be the unknown voltage phase angle at bus $i$. Equation fixing voltage magnitude to a reference (also called target) is simply written $v_i = V^{ref}_i$. Equation fixing voltage phase angle at slack bus $i$ is: $\phi_i = 0$

To build the active and reactive balance equations, Open Load Flow first expresses active and reactive power flowing from a bus to another through a line:

$$p_{i,j}= \rho_iv_i(G_i\rho_iv_i + Y\rho_iv_i\text{sin}(\Xi) - Y\rho_jv_j\text{sin}(\theta))$$

$$q_{i,j}= \rho_iv_i(-B_i\rho_iv_i + Y\rho_iv_i\text{cos}(\Xi) - Y\rho_jv_j\text{cos}(\theta))$$

Where $Y$ is the magnitude of the line complex admittance $\frac{1}{R+jX}$, and $\Xi$ such that: $R+jX = \frac{1}{Y}e^{j(\frac{\pi}{2}-\Xi)}$. $\theta$ satisfies: $\theta= \Xi - A_i + A_j - \phi_i + \phi_j.$

Beware that $p_{i,j}$ is the power that goes out from the bus $i$.

Therefore, active and reactive balance equations are expressed as:

$$ P_i^{in} = \sum_{j \in \delta(i)} p_{i,j}$$

$$ Q_i^{in} = \sum_{j \in \delta(i)} q_{i,j}$$

where $\delta(i)$ is the set of buses linked to $i$ in the network graph.

The resulting non-linear system of equations is solved by default via the Newton-Raphson algorithm.
The underlying principle of the algorithm is the following:
- It starts at a certain point $x_0 = (v_0, \phi_0)$ as an approximate solution to the system of equations;
- Then, in an iterative fashion, it generates a series $x_1, x_2,.., x_k$ of better approximate solutions to the system of equations;
- These iterates $x_k$ are found by solving a system of equations using local Jacobian matrix $J(v,\phi)$ at the previous point $x_{k-1}$;

See **acSolverType** below for more details.

### Other regulation modes

PQ-bus and PV-bus are used to model local voltage magnitude or local reactive power controls. Other controls are supported in OpenLoadFLow:
- Remote voltage control for generators, static var compensators and two and three windings transformers with ratio tap changer. Control shared over several controllers buses is supported ;
- Remote reactive power control for generators ;
- For static var compensator with a voltage set point, the support of a voltage per reactive power control, also called slope, that modifies a bit the local voltage at connection bus. We only support a local control.

#### Remote voltage control

In our explanation, we have two buses. A generator or more is connected to bus $b_1$, that is called controller bus. The remote bus $b_2$, where voltage should reach the target, is called controlled bus. The bus $b_1$ is no longer a PQ-bus and becomes a P-bus: only active power balance is fixed for that bus. Bus $b_2$ becomes a PQV-bus, where the voltage magnitude is fixed at the value defined by the voltage control. To resume:
- At controller bus $b_1$:
    - ${b_1}^{in} = \sum_{j \in v(b_1)} p_{b_1,j}$.
- At controlled bus $b_2$:
    - $P_{b_2}^{in} = \sum_{j \in v(b_2)} p_{b_2,j}$.
    - $Q_{b_2}^{in} = \sum_{j \in v(b_2)} q_{b_2,j}$.
    - $v_{b_2} = V^{c}_{b_1}$.

#### Shared remote voltage control

A remote voltage control is shared when generators (or static var compensators) connected to several controller buses $b_1, ..., b_n$ are controlling the voltage of the same controlled bus $b_c$. Fixing the voltage magnitude at $b_c$ only determines the total reactive power that the controller buses have to generate: the way this total is shared between them has to be modeled too.

Each controller bus $b_i$ has a reactive key $k_i$, normalized so that $\sum_{i} k_i = 1$ over the controller buses that are controlling voltage. Keys are the sum of the keys of the generators of the bus, defined with the same rules as the first steps of the [`reactivePowerDispatchMode`](../loadflow/parameters.md#reactivepowerdispatchmode) parameter: pre-defined reactive keys if all the generators have one, else maximum reactive power range if they are all plausible, else equal keys.

The model relies on one additional unknown per voltage control, $\lambda$, which is the total reactive power generated by all the controller buses to hold the voltage. Each controller bus generates its share $k_i \lambda$ of it. With $Q_{b_i}^{in}$ the part of the reactive power injection at bus $b_i$ that does not depend on the voltage control (loads and generators that are not controlling voltage), the equations are:
- At each controller bus $b_i$:
    - $P_{b_i}^{in} = \sum_{j \in \delta(b_i)} p_{b_i,j}$.
    - $\sum_{j \in \delta(b_i)} q_{b_i,j} - k_i \lambda = Q_{b_i}^{in}$, called the reactive power distribution equation.
- At controlled bus $b_c$:
    - $P_{b_c}^{in} = \sum_{j \in \delta(b_c)} p_{b_c,j}$.
    - $Q_{b_c}^{in} = \sum_{j \in \delta(b_c)} q_{b_c,j}$.
    - $v_{b_c} = V^{c}$.

There is one more unknown ($\lambda$) and one more equation ($v_{b_c} = V^{c}$) than without voltage control, so the system remains square. Summing the distribution equations of all the controller buses shows that $\lambda$ is indeed the total reactive power they generate, and each of these equations states that bus $b_i$ generates the share $k_i$ of it. A remote voltage control with only one controller bus is the particular case where $n = 1$ and $k_1 = 1$.

The equations that are active depend on the state of the controller buses, which is updated by the reactive limits outer loop. They are always switched by pair, each pair being attached to the same bus:

| Bus | State | Active equation |
|---|---|---|
| Controller bus $b_i$ | controlling voltage (PV) | reactive power distribution: $\sum_{j \in \delta(b_i)} q_{b_i,j} - k_i \lambda = Q_{b_i}^{in}$ |
| Controller bus $b_i$ | at a reactive limit (PQ) | reactive power balance: $\sum_{j \in \delta(b_i)} q_{b_i,j} = Q_{b_i}^{in}$, where $Q_{b_i}^{in}$ now includes the reactive limit of the generators |
| Controlled bus $b_c$ | at least one controller bus is controlling voltage | voltage target: $v_{b_c} = V^{c}$ |
| Controlled bus $b_c$ | all the controller buses are at a reactive limit | $\lambda = 0$ |

When a controller bus reaches a reactive limit, only its own equation is switched: the equations of the other controller buses are unchanged, only their keys are normalized again so that they share the remaining reactive power. When all the controller buses have reached a reactive limit, the voltage of the controlled bus is not held anymore and $\lambda$, which no longer appears in any other equation, is set to zero to keep the system square.

A voltage control shared by several transformers, or by several shunt compensators, is modeled the same way. The controller elements that are controlling voltage have to keep the same value of their own variable $x_i$, which is the voltage ratio $\rho_i$ of a transformer or the susceptance $b_i$ of a shunt compensator. The additional unknown $\mu$ of the voltage control is this common value:

| Element | State | Active equation |
|---|---|---|
| Controller element $i$ | controlling voltage | distribution: $x_i - \mu = 0$ |
| Controller element $i$ | not controlling voltage | $x_i$ is held to its current value |
| Controlled bus $b_c$ | at least one controller element is controlling voltage | voltage target: $v_{b_c} = V^{c}$ |
| Controlled bus $b_c$ | none of the controller elements is controlling voltage | $\mu = 0$ |

#### Remote reactive power control

A bus $b_1$ has, through a generator, a remote reactive power control on a branch $(i,j)$. This controller bus is treated as a P-bus: only active power balance is fixed for that bus. The reactive power flowing at side i on line $(i,j)$ is fixed by the control (it could be at side j too). To resume:
- At controller bus $b_1$:
    - $P_{b_1}^{in} = \sum_{j \in v(b_1)} p_{b_1,j}$.
- At controlled branch $(i,j)$:
    - $q_{i,j} = Q^{c}_{b_1}$.

When generators connected to several controller buses are controlling the reactive power of the same branch, the control is modeled like a [shared remote voltage control](#shared-remote-voltage-control): the additional unknown $\lambda$ is the total reactive power generated by the controller buses to hold the reactive power of the branch, and the equation $q_{i,j} = Q^{c}$ at controlled branch plays the role of the voltage target equation. It is replaced by $\lambda = 0$ when none of the controller buses is controlling reactive power anymore.

#### Local voltage control for a static var compensator with a slope

We only support the simple case where:
- Only one generator controlling voltage is connected to a bus. If other generators are present, they should have a local reactive power control ;
- The control is local ;
- No other generators from other controller buses are controlling the bus where the static var compensator is connected. Let's call it $b_1$.

In that case only, the voltage equation at bus $b_1$ is replaced with:

$$v_{b_1} + s \cdot q_{svc} = V^{c}_{b_1}$$

Where $s$ is the slope of the static var compensator.

### Computing HVDC power flow

#### LCC converters

LCC converters can be considered as fixed loads in the load flow. Indeed, on one side of the line is the rectifier station, and on the other side of the line is the inverter station.
The active power flows from the rectifier station to the inverter station, is fixed, and equals to a target value $P$ (AC side). The active power flow at each station at AC side is given by:
- $P_{rectifier}= P$
- $P_{inverter}= (1 - LossFactor_{inverter}) * ((1 - LossFactor_{rectifier}) * (P - P_{LineLoss}))$

Power flows are in load sign convention, the active power at the rectifier AC terminal is positive and the active power at the inverter AC terminal is negative.
The HVDC line losses $P_{LineLoss}$ are described in a dedicated section further below.

The reactive power consumption of each converter on AC side is determined by the configured converter power factor of the converter station in the grid model, representing the ratio between active power $P$ and apparent power $S$.
For each converter, its target reactive power is given by:
- $Q=\mid P*\tan(\cos(powerfactor))\mid$

Note that LCC converters are always absorbing reactive power.

#### VSC converters

VSC converters are self-commutated converters that can be assimilated to generators in the loadflow. There can be two main modes to control active power flow through the line:
- In **active power setpoint** mode, as for LCC converters, on one side of the line is the rectifier station, and on the other side of the line is the inverter station. The active power flow
  from the rectifier station to the inverter station is fixed and equals to a target value $P$ (AC side). The active power flow at each station at AC side is given by:
    - $P_{rectifier}= P$
    - $P_{inverter}= (1 - LossFactor_{inverter}) * ((1 - LossFactor_{rectifier}) * (P - P_{LineLoss}))$

- In **AC emulation** mode, the active power flow between both stations is given by: $P = P_0 + k~(\phi_1 - \phi_2)$
  with $\phi_1$ and $\phi_2$ being the voltage angles at the bus connection for each converter station, and $P_0$ and $k$ being fixed parameters for the HVDC line.
  If $P$ is positive, the converter station 1 is controller, else it is converter station 2. For example, if station 1 is controller, the
  active power flow at each station is given by the formula below (HVDC line losses are described in the next paragraph):
    - $P_{controller} = P_0 + k~(\phi_1 - \phi_2)$
    - $P_{noncontroller} = (1 - LossFactor_{noncontroller}) * ((1 - LossFactor_{controller}) * (P_0 + k~(\phi_1 - \phi_2) - P_{LineLoss}))$

The HVDC line losses are described in a dedicated section further below.

In both control modes (active power setpoint mode or in AC emulation mode), the target value $P$ is bounded by a maximum active power $P_{max}$ that can be either:
- the `maxP` configured for the HVDC line,
- or alternatively separate limit values for both directions using the [HVDC operator active power range IIDM extension](inv:powsyblcore:*:*:#hvdc-operator-active-power-range-extension)
  In AC Emulation, these boundaries are handled through the HVDC AC emulation limit outer loop. After solving the equation system, if the computed active power flow through the HVDC overpasses the limits, saturation is applied by the outer loop.
  Note that this HVDC AC emulation outer loop is only available in AC calculation and in normal DC calculation. The DC Woodbury security analysis does not support AC emulation. The DC sensitivity analysis supports AC emulation but has no outer loop: HVDC lines in AC emulation are modeled with the linear droop law without saturation (see the [sensitivity analysis documentation](../sensitivity/sensitivity.md)).

The reactive power flow on each side of the line depends on whether voltage regulation of the converters is enabled. If the voltage regulation is enabled, then the VSC converter behaves like a generator regulating the voltage.
Otherwise, reactive power of the converter at AC side is given by its reactive power setpoint.

#### HVDC line losses

In both cases of LCC and VSC, the power flows are impacted by losses of the converter stations. In addition to the converter losses, Joule effect (due to resistance in cable) implies line losses in the HVDC line.
The HVDC line losses are calculated assuming nominal DC voltage: $P_{LineLoss} = Ri^2$ with $i = P_1 / V$ with $R$ being the HVDC line resistance, $P_1$ being the active power at the output of the controller
station and $V$ being the HVDC nominal voltage (equals 1 per unit).

## DC flows computing

The DC flows computing relies on several classical assumptions to build a model where the active power flowing through a line depends linearly on the voltage angles at its ends.
In this simple model, reactive power flows and active power losses are totally neglected. The following assumptions are made to ease and speed the computations:
- The voltage magnitude is equal to $1$ per unit at each bus,
- The series conductance $G_{i,j}$ of each line $(i,j)$ is neglected, only the series susceptance $B_{i,j}$ is considered,
- The voltage angle difference between two adjacent buses is considered as very small.

Therefore, the power flows from bus $i$ to bus $j$ following the linear expression:

$$ P_{i,j} = \frac{\phi_i-\phi_j+A_{i,j}}{X_{i,j}} $$

Where $X_{i,j}$ is the serial reactance of the line $(i,j)$, $\phi_i$ the voltage angle at bus $i$ and $A_{i,j}$ is the phase angle shifting on side $j$.

DC flows computing gives a linear grid constraints system.
The variables of the system are, for each bus, the voltage angle $\phi$.
The constraints of the system are the active power balance at each bus, except for the slack bus.
The voltage angle at slack bus is set to zero.
Therefore, the linear system is composed of $N$ variables and $N$ constraints, where $N$ is the number of buses in the network.

We introduce the linear matrix $J$ of this system that satisfies:

If $i$ is the slack bus,

$$J_{i,i} = 1$$

Else:

$$J_{i,i} = \sum_{j \in \delta(i)} \frac{1}{X_{i,j}}$$

$$J_{i,j} = - \frac{1}{X_{i,j}}, \quad \forall j \in \delta(i)$$

where $\delta(i)$ is the set of buses linked to bus $i$ in the network graph. All other entries of $J$ are zero.

The right-hand-side $b$ of the system satisfied:

If $i$ is the slack bus,

$$b_{i} = 0$$

Else:

$$b_{i} = P_i - \sum_{j \in \delta(i)} \frac{A_{i,j}}{X_{i,j}}$$

where $\delta(i)$ is the set of buses linked to bus $i$ in the network graph.

Where $P_i$ is the injection at bus $i$.

This linear system is resumed by:

$$ J\phi = b $$

The grid constraints system takes as variables the voltage angles.
Note that the vector $b$ of right-hand sides is linearly computed from the given injections and phase-shifting angles.

To solve this system, we follow the classic approach of the LU matrices decomposition $J = LU$.
Hence, by solving the system using LU decomposition, you can compute the voltage angles by giving as data the injections and the phase-shifting angles.

## Fast-Decoupled Algorithm
Fast-Decoupled is an algorithm to solve the inner-loop of the load flow problem, like the Newton-Raphson one.
It is activated giving the `FAST_DECOUPLED` value to the [`acSolverType`](../loadflow/parameters.md#acsolvertype) parameter.
The solved equation system is the same as the one solved by Newton-Raphson method.
However, the Jacobian matrix used is decomposed into two smaller matrices, decoupling the active power balance equations from voltage magnitudes variations and reactive power balance equations from voltage phases variations.

Note that "Fast-Decoupled" is the academic name for this algorithm and not a statement about its performances versus the Newton-Raphson algorithm.

### Method
The Fast-Decoupled method is composed of two parts, one relative to the decoupling, another relative to the speeding of the calculations.

The decoupling is obtained by dividing the Jacobian matrix into two matrices, one relative to voltage phases variables and active power equations, the other relative to voltage magnitudes variables and reactive power equations.
Combining those two smaller matrices, one can obtain an approximation of the real Jacobian, where some terms have been discarded.

By approximating more terms on top of the Jacobian structure simplification,
the algorithm provides two Jacobian matrices that are constant, with respect to the multiplication by a diagonal matrix.
Thus, the LU decomposition of the two Jacobian matrices is done only once, at the start of the first Fast-Decoupled iteration.

Regarding state vector scaling, the Fast-Decoupled uses both personalized max voltage change and line-search routines.
Without these routines, the algorithm struggles to converge on realistic large networks, as it has a simplified vision of the impact of the system variables.
Note that [`stateVectorScalingMode`](../loadflow/parameters.md#statevectorscalingmode) is not taken into account.

### Limitations
The current implemented version cannot compute when one of the following parameter is activated:
- [`asymmetrical`](../loadflow/parameters.md#asymmetrical),
- [`hvdcAcEmulation`](inv:powsyblcore:*:*:#param-lf-hvdc-ac-emulation)

In case where the user has selected both the Fast-Decoupled algorithm and one of this parameter, an exception is triggered.

Users should notice that default parameters are optimized for the Newton-Raphson algorithm, as it is the default one.
When the Fast-Decoupled algorithm is used, we recommend these values for some convergence parameters:
- [`maxNewtonRaphsonIterations`](../loadflow/parameters.md#maxnewtonraphsoniterations): 75,
- [`lineSearchStateVectorScalingMaxIteration`](../loadflow/parameters.md#linesearchstatevectorscalingmaxiteration): 4,
- [`lineSearchStateVectorScalingStepFold`](../loadflow/parameters.md#linesearchstatevectorscalingstepfold): `3/2 = 1.5`.

## AC DC flows computing

AC DC flows computing in OpenLoadFLow is similar to AC flows computing, but with AC and DC equations in the same system.
The unknowns are voltage magnitude and phase angle for each AC bus, voltage for each DC bus, and active/reactive
power for each voltage source converter.<br>
The equations remain the same as AC load flow for the AC parts of the network flows computing. The DC parts are modelled with the following equations.

### DC bus

At least one DC bus must be connected to the ground in each DC network, its potential is therefore set to 0.
Therefore, symmetrical configuration are currently not supported.<br>
Each other DC bus introduces an equation of current balance: $\sum_{i} I_i = 0$ where $I_i$ are the currents going out of the DC bus.

### DC Line and DC switch

Each DC line adds one term to each of its two connected DC buses current balance:

$\sum_{i} I_i + \frac{V_1 - V_2}{R}= 0$ for dcBus1

$\sum_{i} I_i - \frac{V_1 - V_2}{R}= 0$ for dcBus2

If a DC line is disconnected on any side, no current can pass through it.

DC switches may have non-zero resistances. In this case they contribute to the load flow computation in the same way as a DC line with the same resistance.

### Line Commutated Converter

Line commutated converters are not supported yet by Open Load Flow.

### Voltage source converters

Voltage source converters are the links between AC and DC networks. They are linked to a single AC bus and two
DC buses. Please note that converters with a second optional AC terminal are not supported by Open Load Flow.

#### Control modes

If a terminal of the converter is disconnected, the converter is not included in the load flow, and none of the equations below is added.

The converter can control either the power received by the AC network (`P_PCC` control mode)
or the voltage between its two DC buses (`V_DC` control mode).
At least one of the voltage source converters of the DC network must control the voltage (i.e. be in `V_DC` or `DC_DROOP` mode).
If a DC network has only converters in `P_PCC` mode, they will be automatically set in `V_DC` mode with the DC nominal voltage as target voltage.

In addition to the control modes `P_PCC`, `V_DC` and `DC_DROOP`, the voltage source converter can be set in two modes :
- Reactive power control mode, in which it imposes the reactive power received from AC to DC, which is 0 by default.
  In this case, the AC voltage is not fixed.
- Voltage regulator control mode, in which it imposes the voltage at its AC Bus. In this case the reactive power is not
  fixed.

**Warning:** At the moment, the active and reactive power control and the AC voltage control are enforced at the converter AC terminal, not at its PCC terminal.

Let $P_{AC}$ be the power flow injected by the AC network into the converter.
This sign convention means that $P_{AC}>0$ if the power flows from AC to DC and $P_{AC}<0$ otherwise.

If the converter is in `P_PCC` control mode, then $P_{AC}$ is set to $P_{Ref}$ :

$$P_{AC} = P_{Ref}$$

If the converter is in `V_DC` control mode, so the voltage between its two DC buses is set :

$$V_{1} - V_{2} = V_{Ref}$$

If the converter is in `DC_DROOP` control mode, then a relation `V_DC = f(P_AC)` is set (see [below](#multi-segment-droop-control))

Similarly, if the converter controls reactive power, $Q_{AC}$ is set to $Q_{Ref}$:

$$Q_{AC} = Q_{Ref}$$

Else the converter controls the AC voltage, $V_{AC}$ is set to $V_{Ref}$:

$$V_{AC} = V_{Ref}$$

On the AC bus, the active and reactive power injected into the converter are added to its power balance.<br>
On the DC side, the current $I_{Conv}$ flowing in the converter from dcBus1 to dcBus2 is added to the current balances of dcBus1 and dcBus2

$\sum_{i} I_i + I_{Conv} = 0$ for dcBus1

$\sum_{i} I_i - I_{Conv}= 0$ for dcBus2

#### Power and loss equations

The last equation of converters ensures the conservation of power between AC and DC.

$$P_{DC} + P_{AC} = P_{Loss}$$

with:
- $P_{AC}$ the power injected by the AC network into the converter
- $P_{Loss}$ (non-negative) the converter losses depending on AC current. Its computation is detailed below.
- $P_{DC} = I_{Conv} \cdot (V_1-V_2)$ the power injected by the DC network into the converter.

If the converter acts as a rectifier, AC injects power in DC, thus $P_{DC}<0$ and $P_{AC}>0$, so we have :

$$
-|P_{DC}| + P_{AC} = P_{Loss}
$$
$$
|P_{DC}| = |P_{AC}| - P_{Loss}
$$

And if the converter acts as an inverter, DC injects power in AC, thus $P_{DC}>0$ and $P_{AC}<0$, so we have :

$$
P_{DC} - |P_{AC}| = P_{Loss}
$$
$$
|P_{AC}| = |P_{DC}| - P_{Loss}
$$

In both cases, there is a loss of power when passing through the converter.


$P_{Loss}$ is defined as :<br>

$$
P_{Loss} = IdleLoss + SwitchingLoss \cdot |I_{Conv}| + ResistiveLoss \cdot I_{Conv}^{2}
$$


Idle loss, switching loss and resistive loss are loss factors that depend on the converter.

Using the previous equation of power conservation between AC and DC, we have

$$
I_{Conv} \cdot (V_1-V_2) + P_{AC} = IdleLoss + SwitchingLoss \cdot |I_{Conv}| + ResistiveLoss \cdot I_{Conv}^{2}
$$

#### Multi-segment droop control

In `DC_DROOP` control mode, the converter does not hold a fixed power or a fixed DC voltage.
Instead it follows a **droop law** that ties its active power to its DC voltage, so that the
converter naturally shares in regulating the DC voltage of the network:

$$U_{dc} = V_{Ref} + k(U_{dc}) \cdot (P_{AC} - P_{Ref})$$

with:
- $P_{AC}$ the active power injected by the AC network into the converter,
- $U_{dc} = V_1 - V_2$ the pole-to-pole DC voltage of the converter,
- $(V_{Ref}, P_{Ref})$ the reference point read from the droop curve,
- $k(U_{dc})$ the droop coefficient, i.e. the slope of $U_{dc}$ versus $P_{AC}$.

$U_{dc} \rightarrow k(U_{dc})$ is piecewise constant, which makes $U_{dc} \rightarrow P_{AC}$ piecewise linear.
The droop curve passes through the converter setpoint $(targetVdc, targetP)$. This anchors its
position in the $(U_{dc}, P)$ plane. A `DC_DROOP` converter must therefore have a droop curve
and both `targetP` and `targetVdc` defined. All $k$ coefficients across the curve's bands must share
the same strict sign (all positive or all negative): a $k=0$ band leaves its reference power undefined
when positioning it on the curve, and a sign change would break the band lookup — two different
$P_{AC}$ values could then land on the same $U_{dc}$, so a solved $U_{dc}$ would no longer point back
to a single band.

Note that if the solved $U_{dc}$ falls below the lowest band or above the highest band, the nearest
band's coefficient is used (clamping), so $k$ is always defined.

The reported solution is self-consistent: for each converter, the applied $k$ is the one its
curve assigns to that converter's own solved $U_{dc}$, provided that the load flow computation converges.

#### Active power limits
If the converter has active power limits defined in the IIDM model and the parameter [useActiveLimits](../loadflow/parameters.md#useactivelimits) is set to true, OpenLoadFlow ensures the converter active power stays within the defined bounds (`minP`, `maxP`).
- If the converter is in `P_PCC` mode, OpenLoadFlow checks that its `targetP` is between `minP` and `maxP` and throws an exception otherwise.
- If the converter is in `V_DC` or `DC_DROOP` mode, and it exceeds one of its active power limit, its active power is saturated to this limit by switching the converter to `P_PCC` mode with the exceeded limit as new `targetP`. 
If this control mode switch leads to an invalid DC configuration (i.e. missing DC voltage regulation), the load flow fails. No de-saturation mechanism is implemented.
- If several converters in the same DC component exceed their limits, only the one of them enters saturation mode at a time. The selected converter is the one the furthest from its active power limits. 