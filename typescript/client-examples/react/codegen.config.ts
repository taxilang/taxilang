import type {CodegenConfig} from '@orbitalhq/taxiql-client';

const config: CodegenConfig = {
  documents: ['./src/**/*.{js,jsx,ts,tsx}'],
  taxiConf: '../taxi/taxi.conf',
  outputDir: './src/generated',
};

export default config;
