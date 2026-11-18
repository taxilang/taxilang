/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_ORBITAL_URL: string
  readonly VITE_ORBITAL_ORG: string
  readonly VITE_ORBITAL_WORKSPACE: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
