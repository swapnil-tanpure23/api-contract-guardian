import { useQuery } from '@tanstack/react-query';
import { api } from '../api/client';
import type { Repository, Specification } from '../api/types';

export interface SpecificationOption extends Specification {
  repository: Repository;
  label: string;
}

/** Every registered API specification in the organization, labelled "owner/repo: path". */
export function useSpecifications() {
  return useQuery({
    queryKey: ['specifications'],
    queryFn: async ({ signal }): Promise<SpecificationOption[]> => {
      const repos = await api.listRepositories(signal);
      const lists = await Promise.all(
        repos.items.map(async (repository) =>
          (await api.listSpecifications(repository.id, signal)).map((s) => ({
            ...s,
            repository,
            label: `${repository.fullName}: ${s.specPath}`,
          })),
        ),
      );
      return lists.flat().sort((a, b) => a.label.localeCompare(b.label));
    },
  });
}
