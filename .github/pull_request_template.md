<!-- Fixes #XYZ (where XYZ is the issue number from the issue tracker) -->

<!-- TODO description of the change -->

<!-- if the PR is still a WIP, create it as a draft PR (or convert it into one) -->

## Checklist
- [ ] tested the solution locally and it works 
- [ ] ran the code formatter (`scala-cli fmt .`)
- [ ] ran `scalafix` (`./mill -i __.fix`)
- [ ] ran reference docs auto-generation (`./mill -i 'generate-reference-doc[]'.run`)
- [ ] updated the dependency lock file, if dependencies changed (`DEPENDENCY_LOCK_WRITE=true ./mill -i dependencyLock.write`)

## How much have your relied on LLM-based tools in this contribution?

<!-- 
  State clearly in the pull request description, 
  whether LLM-based tools were used and to what extent 

  (extensively/moderately/minimally/not at all)
-->

<!--
  Refer to our [LLM usage policy](https://github.com/scala/scala3/blob/main/LLM_POLICY.md) for rules and guidelines
  regarding usage of LLM-based tools in contributions.
-->

## How was the solution tested?

<!-- 
  If automated tests are included, mention it.
  If they are not, explain why and how the solution was tested.
-->

## Additional notes

<!-- Placeholder for any extra context regarding this contribution. -->

<!-- When in doubt, check[our contribution guide](https://github.com/VirtusLab/scala-cli/blob/main/CONTRIBUTING.md) -->
