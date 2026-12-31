import type { SetupStatus } from "@/features/setup/domain/models";
import { queryClient } from "@/app/query-client";
import { appQueryKeys, SETUP_STATUS_STALE_MS } from "@/presentation/query-keys";
import type { SetupUseCases } from "@/features/setup/application/setup-use-cases";

const SETUP_STATUS_QUERY_KEY = appQueryKeys.setupStatus;

const SETUP_REQUIRED_DEDUP_MS = 1_000;

export function currentSetupState(setup: SetupUseCases): Promise<SetupStatus> {
  const staleTime = queryClient.getQueryData<SetupStatus>(SETUP_STATUS_QUERY_KEY)?.setupRequired
    ? SETUP_REQUIRED_DEDUP_MS
    : SETUP_STATUS_STALE_MS;
  return queryClient.fetchQuery({
    queryKey: SETUP_STATUS_QUERY_KEY,
    queryFn: ({ signal }) => setup.status(signal),
    retry: false,
    staleTime,
  });
}

export function clearSetupState(): void {
  queryClient.removeQueries({ queryKey: SETUP_STATUS_QUERY_KEY });
}

export function invalidateSetupState(): void {
  void queryClient.invalidateQueries({ queryKey: SETUP_STATUS_QUERY_KEY, refetchType: "none" });
}
