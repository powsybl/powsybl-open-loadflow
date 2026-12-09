# Voltage initialization

The AC solvers (Newton-Raphson, Fast-Decoupled, ...) start from an initial point $x_0 = (v_0, \phi_0)$, as described in
[AC flows computing](equations.md#ac-flows-computing). This initial point is given by a voltage initializer, selected by the
PowSyBl Core [`voltageInitMode`](inv:powsyblcore:*:*:#param-lf-voltage-init-mode) parameter and the Open Load Flow
[`voltageInitModeOverride`](../loadflow/parameters.md#voltageinitmodeoverride) parameter:

| `voltageInitModeOverride` | `voltageInitMode` | initial voltage magnitude $v_i$          | initial voltage angle $\phi_i$ |
|---------------------------|-------------------|------------------------------------------|--------------------------------|
| `NONE`                    | `UNIFORM_VALUES`  | $1$                                      | $0$                            |
| `NONE`                    | `PREVIOUS_VALUES` | previous value                           | previous value                 |
| `NONE`                    | `DC_VALUES`       | $1$                                      | DC load flow                   |
| `VOLTAGE_MAGNITUDE`       | ignored           | [voltage magnitude](#voltage-magnitude)  | $0$                            |
| `FULL_VOLTAGE`            | ignored           | [voltage magnitude](#voltage-magnitude)  | DC load flow                   |

The voltage initializer is only used for the first solver run of a load flow. When an outer loop requires to run the
solver again, the solver restarts from the solution of the previous run, as with `PREVIOUS_VALUES`.

The other unknowns of the AC equation system (for instance $\rho_1$ or $A_1$ of a branch when the transformer voltage or
phase control is solved as part of the equation system, or the susceptance of a shunt with voltage control) are
initialized from their current value in the network, whatever the voltage initializer.

## Uniform values

All buses are initialized with $v_i = 1$ per unit and $\phi_i = 0$.

For [AC DC flows computing](equations.md#ac-dc-flows-computing), the two DC buses of each voltage source converter are
initialized with different voltages ($1$ and $0$ per unit) so that the converters initially see a non-zero DC voltage.
The other DC buses are initialized with $1$ per unit.

## Previous values

Each bus is initialized with the voltage magnitude and angle of the network state, $v_i$ being the bus voltage divided by
its nominal voltage. If a bus has no voltage magnitude or angle, an exception is thrown.

This initializer is also used internally, for instance to restart the solver between outer loop iterations, or in
security analysis to compute post-contingency states from the pre-contingency one. In these contexts, buses with no
previous value fall back to the [uniform values](#uniform-values).

## DC values

All buses are initialized with $v_i = 1$ per unit, and the voltage angles $\phi_i$ are the solution of a
[DC load flow](equations.md#dc-flows-computing) run on the same network with the same
[`dcUseTransformerRatio`](inv:powsyblcore:*:*:#param-lf-dc-use-transformer-ratio) and
[`dcApproximationType`](../loadflow/parameters.md#dcapproximationtype) parameters. The active power mismatch is
distributed as in the AC load flow ([`distributedSlack`](inv:powsyblcore:*:*:#param-lf-distributed-slack) or
[`areaInterchangeControl`](../loadflow/parameters.md#areainterchangecontrol), with the same
[`balanceType`](inv:powsyblcore:*:*:#param-lf-balance-type)); the
resulting generator and load active power targets are only used for the initialization and are restored before the AC
load flow. Phase control is not taken into account in this DC load flow. If it fails, an exception is thrown.

DC values initialization is not supported for [AC DC flows computing](equations.md#ac-dc-flows-computing).

## Voltage magnitude

This initializer computes the voltage magnitudes $v_i$ by solving a linear system with one unknown per bus, and leaves
$\phi_i = 0$. It is useful for networks with voltages far from $1$ per unit, for instance with transformer rated voltages
very far from bus nominal voltages, where uniform values are a poor starting point.

For each bus $i$:
- if its voltage is controlled by generators (locally or remotely, $i$ being the controlled bus), or by transformers when
  [`transformerVoltageControlOn`](inv:powsyblcore:*:*:#param-lf-transformer-voltage-control-on) is true, its voltage
  magnitude is fixed to the target:

  $$v_i = V^{ref}_i$$

- otherwise, its voltage magnitude is the weighted average of the voltages of its neighbors, each brought to the voltage
  level of bus $i$ by the voltage ratio of the branch:

  $$v_i = \frac{\sum_{j \in \delta(i)} b_{i,j} \, r_{i,j} \, v_j}{\sum_{j \in \delta(i)} b_{i,j}}$$

where $\delta(i)$ is the set of buses linked to $i$ by a branch connected at both sides. If several branches link $i$
and $j$, their weights are summed and their voltage ratios averaged.

The weight $b_{i,j}$ and the voltage ratio $r_{i,j}$ of a branch are computed from its [$\Pi$ model](equations.md#grid-modeling):

$$b_{i,j} = \frac{\rho_1}{\max(|X|, \epsilon)}$$

$$r_{i,j} = \begin{cases} \rho^{eff} & \text{if } i \text{ is the bus at side 2 of the branch} \\ 1 / \rho^{eff} & \text{if } i \text{ is the bus at side 1 of the branch} \end{cases}$$

where $\epsilon$ is the [`lowImpedanceThreshold`](../loadflow/parameters.md#lowimpedancethreshold), and $\rho^{eff}$ is the
effective voltage ratio of the branch, defined below. The phase shift $A_1$ is not taken into account.

### Effective voltage ratio

Let $z = R + jX$ be the series impedance of the branch, and $y_1 = G_1 + jB_1$ and $y_2 = G_2 + jB_2$ its shunt admittances
at side 1 and side 2. The effective voltage ratio is the ratio between the voltages at side 2 and side 1 imposed by the
branch when no load flows through it, its shunt admittances included:
- With side 2 open, the current through $z$ only flows into $y_2$, and $\frac{v_2}{v_1} = \frac{\rho_1}{|1 + y_2 z|}$.
- With side 1 open, the current through $z$ only flows into $y_1$, and $\frac{v_2}{v_1} = \rho_1 |1 + y_1 z|$.

The effective voltage ratio is the geometric mean of these two no-load voltage ratios:

$$\rho^{eff} = \rho_1 \sqrt{\frac{|1 + y_1 z|}{|1 + y_2 z|}}$$

with $|1 + y z| = \sqrt{(1 + G R - B X)^2 + (G X + B R)^2}$. If $|1 + y_1 z|$ or $|1 + y_2 z|$ is zero or not finite,
$\rho^{eff} = \rho_1$.

The geometric mean has the following properties:
- For a branch with identical shunt admittances at both sides ($y_1 = y_2$), as most lines, $\rho^{eff} = \rho_1$: the
  voltage rise at the open end due to the line charging is the same in both directions and cancels out.
- For a branch whose shunt admittances carry a voltage transformation, for instance the $\Pi$ equivalent of a
  transformer resulting from a network reduction, $\rho^{eff}$ is the ratio of this transformation.
- The no-load voltage ratios being physical properties of the branch, $\rho^{eff}$, as well as the weight $b_{i,j}$ (the
  admittance of the branch on a $V^{nom}_1 V^{nom}_2$ base), do not depend on the way a line connecting buses of different
  nominal voltages is converted to per unit, i.e. they are identical for both values of the
  [`linePerUnitMode`](../loadflow/parameters.md#lineperunitmode) parameter: with `RATIO`, the nominal voltage ratio of the
  line is $\rho_1$, and with `IMPEDANCE`, it is carried by the shunt admittances.

## Full voltage

This initializer combines the two previous ones: the voltage magnitudes $v_i$ are initialized with the
[voltage magnitude](#voltage-magnitude) initializer, and the voltage angles $\phi_i$ with the
[DC values](#dc-values) initializer.

Voltage magnitude and full voltage initializations are not supported for
[AC DC flows computing](equations.md#ac-dc-flows-computing).
