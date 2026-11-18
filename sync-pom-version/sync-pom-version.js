#!/usr/bin/env node

const fs = require('fs');
const path = require('path');
const { XMLParser } = require('fast-xml-parser');
const { Command } = require('commander');

/**
 * Updates package.json version with the version from the nearest pom.xml
 * (in the current directory, or the closest one above it).
 * Can replace -SNAPSHOT with a semver beta version if buildNumber is provided,
 * and can pin dependencies that are released alongside this package to the same version.
 *
 * Usage:
 *   sync-pom-version
 *   sync-pom-version --build 123
 *   sync-pom-version --build 123 --pin @orbitalhq/taxiql-codegen-cli-darwin @orbitalhq/taxiql-codegen-cli-linux
 */

// Parse command line arguments
const program = new Command();
program
   .option('-b, --build <number>', 'build number to replace -SNAPSHOT with a beta version')
   .option('-p, --pin <packages...>', 'dependencies to set to exactly the same version')
   .parse(process.argv);

const options = program.opts();
const buildNumber = options.build;
const pinnedPackages = options.pin ?? [];

function findPom(dir) {
   const candidate = path.join(dir, 'pom.xml');
   if (fs.existsSync(candidate)) {
      return candidate;
   }
   const parent = path.dirname(dir);
   if (parent === dir) {
      throw new Error(`No pom.xml found in ${process.cwd()} or any directory above it`);
   }
   return findPom(parent);
}

// Read POM file
try {
   // Read pom.xml content
   const pomPath = findPom(process.cwd());
   console.log(`Reading version from ${pomPath}`);
   const pomContent = fs.readFileSync(pomPath, 'utf8');

   // Parse XML to extract version
   const parser = new XMLParser();
   const pomData = parser.parse(pomContent);

   let version;

   // Check if version is directly in the project
   if (pomData.project && pomData.project.version) {
      version = pomData.project.version;
      console.log(`Found version in pom.xml: ${version}`);
   }
   // Check if version is in the parent
   else if (pomData.project && pomData.project.parent && pomData.project.parent.version) {
      version = pomData.project.parent.version;
      console.log(`No direct version found. Using parent version: ${version}`);
   } else {
      console.error('Error: Could not find version in pom.xml or parent');
      process.exit(1);
   }
   console.log(`Found version in pom.xml: ${version}`);

   // Handle -SNAPSHOT replacement if buildNumber is provided
   if (buildNumber && version.includes('-SNAPSHOT')) {
      // According to semver, pre-release versions should be formatted as: X.Y.Z-beta.N
      version = version.replace('-SNAPSHOT', `-beta.${buildNumber}`);
      console.log(`Updated version to: ${version} (replaced -SNAPSHOT with -beta.${buildNumber})`);
   } else if (buildNumber && !version.includes('-SNAPSHOT')) {
      console.log(`Build number provided but version ${version} is not a SNAPSHOT - keeping version as is`);
   }

   // Read package.json
   const packagePath = path.resolve(process.cwd(), 'package.json');
   const packageContent = fs.readFileSync(packagePath, 'utf8');
   const packageData = JSON.parse(packageContent);

   // Update version
   const oldVersion = packageData.version;
   packageData.version = version;

   const dependencyFields = ['dependencies', 'optionalDependencies', 'peerDependencies', 'devDependencies'];
   pinnedPackages.forEach(name => {
      const field = dependencyFields.find(field => packageData[field]?.[name] !== undefined);
      if (!field) {
         throw new Error(`Cannot pin ${name}: it isn't a dependency in package.json`);
      }
      packageData[field][name] = version;
      console.log(`Pinned ${field}.${name} to ${version}`);
   });

   // Write updated package.json
   fs.writeFileSync(
      packagePath,
      JSON.stringify(packageData, null, 2) + '\n',
      'utf8'
   );

   console.log(`Updated package.json version from ${oldVersion} to ${version}`);

} catch (error) {
   console.error(`Error: ${error.message}`);
   process.exit(1);
}
