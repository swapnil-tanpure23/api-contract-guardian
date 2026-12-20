package com.example.apiguardian.analysis.domain;

import com.example.apiguardian.specification.domain.NormalizedContract;
import java.util.List;

/** Port: compute semantic (not textual) differences between two normalized contracts. */
public interface ContractDiffEngine {

    /** Changes in a deterministic order: same inputs always yield the same list. */
    List<ContractChange> compare(NormalizedContract base, NormalizedContract head);
}
