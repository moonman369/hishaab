// Public surface of @hishaab/api. Everything under ./generated is produced by `pnpm api:generate`.
export * from './generated/endpoints';
export * from './generated/model';
export { customFetch, setApiFetcher } from './mutator';
export type { ApiFetcher } from './mutator';
