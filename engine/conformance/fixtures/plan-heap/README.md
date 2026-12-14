# Plan process heap fixtures

`cases.txt` contains `name|requirement|cli words|override|expected JVM argument` lines.
The CLI field is empty or contains words separated by a space. `<unset>` means no
`AE_PLAN_MAX_HEAP` in the environment; the empty field means it is set to the empty
string. `<none>` means the launcher adds no argument. Every other expected value is
exactly one argument, even if it contains spaces.

An `R-PHEAP-4` case also expects Java to fail at startup with a nonzero status and a
diagnostic on standard error. It does not pin the text of that diagnostic.
