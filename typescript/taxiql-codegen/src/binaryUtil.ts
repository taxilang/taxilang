import {ChildProcess, spawn} from 'child_process';
import {createRequire} from 'module';
import process from 'process';

const require = createRequire(import.meta.url);

// The platforms we publish a binary for, and the package each is in
const binaryDistributionPackages: Partial<Record<NodeJS.Platform, string>> = {
   darwin: 'taxiql-codegen-cli-darwin',
   linux: 'taxiql-codegen-cli-linux',
   freebsd: 'taxiql-codegen-cli-linux',
};

const BINARY_NAME = 'taxiql-codegen-cli';

function getBinaryPath(): string {
   const packageName = binaryDistributionPackages[process.platform];
   if (!packageName) {
      throw new Error(`taxiql-codegen doesn't support ${process.platform}. It runs on macOS (Apple silicon) and Linux (x64).`);
   }
   try {
      // Fails if npm didn't install the optional dependency
      return require.resolve(`@orbitalhq/${packageName}/bin/${BINARY_NAME}`);
   } catch (e) {
      try {
         // When developing this package, the binary is copied here
         return require.resolve(`../packages/${process.platform === 'freebsd' ? 'linux' : process.platform}/bin/${BINARY_NAME}`);
      } catch (e) {
         throw new Error(`The TaxiQL codegen binary (@orbitalhq/${packageName}) isn't installed. ` +
            `It's an optional dependency for ${process.platform}/${process.arch}: reinstall without --no-optional / --omit=optional.`);
      }
   }
}

export default function runBinary(args: string[]): ChildProcess {
   return spawn(getBinaryPath(), args, {stdio: 'pipe'});
}
