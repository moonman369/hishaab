import { QueryClient } from '@tanstack/react-query';
import { ApiProblem } from '@hishaab/core';

export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // Retrying a 4xx never helps; network errors and 5xx get two more tries.
      retry: (count, error) => !(error instanceof ApiProblem && error.status >= 400 && error.status < 500) && count < 2,
    },
  },
});
