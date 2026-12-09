# Network reduction

Network reduction is a technique used in power system analysis to simplify large-scale electrical networks 
while preserving their electrical characteristics on a specific area of interest (the internal zone). 
PowSyBl Open Load Flow provides an implementation of network reduction based on the Ward equivalent method.

```{warning}
Network reduction is a **beta feature** under development. Known limitations are:
- Only the main synchronous component is considered in the internal zone.
Any additional component is considered external and thus will be reduced.
- Phase shifters in the external zone aren't properly handled. It is assumed the ward equivalent matrix is symmetrical,
which is not the case when a phase shifter is present in the external zone. The reduction process will complete
 but the calculated equivalent may not be accurate.
- HVDC lines in the network aren't supported.
```

```{toctree}
---
maxdepth: 2
---
getting_started.md
ward.md
parameters.md
```
