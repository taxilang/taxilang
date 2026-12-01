package lang.taxi.cli.commands

import lang.taxi.generators.TaxiEnvironment
import lang.taxi.generators.TaxiProjectEnvironment

interface ShellCommand<T : TaxiEnvironment> {
   val name: String

   /**
    * Example command lines, shown in the command's help. eg: `taxi set-version 1.2.0`
    */
   val examples: List<String>
      get() = emptyList()

   fun execute(environment: T)
}

interface ProjectlessShellCommand : ShellCommand<TaxiEnvironment>
interface ProjectShellCommand : ShellCommand<TaxiProjectEnvironment>
