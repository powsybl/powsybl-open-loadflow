# Inputs

The Open Load Flow security analysis is based on the [PowSyBl Core security analysis](inv:powsyblcore:*:*#simulation/security/index). Not all the inputs are supported, please read the page for precision on what is supported by this implementation.

## Supported contingencies

Only the following contingencies are currently implemented in Open load flow:

- `BusContingency`
- `BusbarSectionContingency`
- `SwitchContingency`
- `LineContingency`
- `TwoWindingsTransformerContingency`
- `TieLineContingency`
- `BoundaryLineContingency`
- `GeneratorContingency`
- `LoadContingency`
- `ShuntCompensatorContingency`
- `StaticVarCompensatorContingency`
- `BusbarSectionContingency`
- `BatteryContingency`
- `ThreeWindingsTransformerContingency`
- `HvdcLineContingency`

See more details on [Powsybl Core security contingencies](inv:powsyblcore:*:*#security-contingencies) documentation.

## Supported remedial actions

Only the following remedial actions are currently implemented in Open load flow:

- `LoadAction`
- `SwitchAction`
- `TerminalsConnectionAction` (Only supporting actions on branches and three windings transformers terminals)
- `PhaseTapChangerTapPositionAction`
- `RatioTapChangerTapPositionAction`
- `ShuntCompensatorPositionAction`
- `GeneratorAction`
- `HvdcAction`
- `AreaInterchangeTargetAction`

Note: Some limitations in the use of these actions exist, please read the documentation about the [security analysis specific parameters](parameters).

See more details on [Powsybl Core security remedial actions](inv:powsyblcore:*:*#security-remedial-actions) documentation.

## Supported limit scalings

Only following limit scaling definition is supported:
- Current limit type only (`LimitType.CURRENT` as limit type)
- All contingency contexts are supported: `ALL` (pre-contingency state and all contingencies), `NONE` (pre-contingency state only), `ONLY_CONTINGENCIES` (all the post-contingency states, and their post-actions states) and `SPECIFIC` (the post-contingency states of the given contingency, and its post-actions states)
- Not Monitoring only (`monitoringOnly=false`), it affects the reported violations and the conditions for applying remedial actions
- Maximum two duration criteria can be provided, and they should be of the same type
- All network element criteria types are supported (`IdentifiableCriterion`, `NetworkElementIdListCriterion`, `LineCriterion`, `TwoWindingsTransformerCriterion`, ...). Without any criterion, the limit scaling applies to all the network elements.
- The operational limits groups selection (`operationalLimitsGroupIdsSelection`) of a limit scaling restricts both the scaled and the monitored groups:
  - without selection, the scaling applies to all the selected operational limits groups of the network element, which are the ones monitored;
  - with a selection, for the network elements and states where the scaling applies, only the listed groups are monitored (even if they are not the selected ones of the network element), and the scaling is only applied to them. If several applicable scalings list groups, the union of the listed groups is monitored. A scaling without selection then also applies to these groups.
  - a scaling with a scaling factor of 1 can thus be used to only choose the monitored groups.

So if you want to use limit scalings you can follow this kind of example:
```
double value = 0.95;
List<NetworkElementCriterion> networkElementCriteria = List.of(
    new LineCriterion(new TwoCountriesCriterion(List.of(Country.FR), List.of(Country.BE)), null),
    new TwoWindingsTransformerCriterion(new SingleCountryCriterion(List.of(Country.BE)), null)
);
List<LimitDurationCriterion> durationCriteria = List.of(new EqualityTemporaryDurationCriterion(10), new EqualityTemporaryDurationCriterion(60));
List<String> operationalLimitsGroupIdsSelection = Collections.emptyList();

// Through the builder
    
LimitScaling limitScaling = LimitScaling.builder(LimitType.CURRENT, value)
    .withNetworkElementCriteria(durationCriteria)
    .withLimitDurationCriteria(operationalLimitsGroupIdsSelection)
    .withOperationalLimitsGroupIdSelection(Collections.emptyList())
    .build();

// Or through the constructor

LimitScaling limitScaling = new LimitScaling(
    LimitType.CURRENT,
    value,
    false,
    ContingencyContext.all(),
    networkElementCriteria,
    durationCriteria,
    operationalLimitsGroupIdsSelection
);
```

### Monitoring different operational limits groups in N and in N-1

Combining the contingency context, the network element criteria and the operational limits groups selection of limit scalings, a network element can be monitored with a given operational limits group in the pre-contingency state, and with another one in the post-contingency states. For instance, to monitor the line `NHV1_NHV2_1` with its group `A` in N and with its group `B` in N-1:
```java
NetworkElementIdListCriterion line = new NetworkElementIdListCriterion(Set.of("NHV1_NHV2_1"));

LimitScaling groupAInN = LimitScaling.builder(LimitType.CURRENT, 1.)
    .withContingencyContext(ContingencyContext.none())
    .withNetworkElementCriteria(line)
    .withOperationalLimitsGroupIdSelection("A")
    .build();

LimitScaling groupBInN1 = LimitScaling.builder(LimitType.CURRENT, 1.)
    .withContingencyContext(ContingencyContext.onlyContingencies())
    .withNetworkElementCriteria(line)
    .withOperationalLimitsGroupIdSelection("B")
    .build();
```
A scaling factor of 1 keeps the limits unchanged. Violations are then reported with the operational limits group they were detected on. The network elements which are not targeted by these limit scalings are still monitored with their selected operational limits groups in all the states.

See more details on [Powsybl Core security limit scalings](inv:powsyblcore:*:*#security-limit-scalings) documentation.
