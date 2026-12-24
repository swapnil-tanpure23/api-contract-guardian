package com.example.apiguardian.support;

import com.example.apiguardian.explanation.application.AiServiceClient;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Scripted AI service. By default it answers like a well-behaved model: one explanation per finding,
 * citing the finding and exactly the context it was given.
 */
public class FakeAiServiceClient implements AiServiceClient {

    public enum Mode { GROUNDED, FALLBACK, RETRYABLE_ERROR, PERMANENT_ERROR }

    private volatile Mode mode = Mode.GROUNDED;
    private final List<ExplanationRequest> requests = Collections.synchronizedList(new ArrayList<>());

    public void mode(Mode mode) {
        this.mode = mode;
    }

    public List<ExplanationRequest> requests() {
        return requests;
    }

    public void reset() {
        mode = Mode.GROUNDED;
        requests.clear();
    }

    @Override
    public ExplanationResponse explain(ExplanationRequest request) {
        requests.add(request);
        switch (mode) {
            case RETRYABLE_ERROR -> throw new AiServiceException("AI service returned HTTP 503", true, null);
            case PERMANENT_ERROR -> throw new AiServiceException("AI service rejected the request with HTTP 422", false, null);
            default -> {
            }
        }
        boolean fallback = mode == Mode.FALLBACK;
        Map<String, ContextItem> context = request.context().stream()
                .collect(Collectors.toMap(ContextItem::id, Function.identity()));
        List<Explanation> explanations = new ArrayList<>();
        for (FindingInput f : request.findings()) {
            List<Citation> citations = new ArrayList<>();
            citations.add(new Citation("FINDING", f.fingerprint(), f.ruleId(), f.headPointer() != null
                    ? f.headPointer() : f.basePointer(), null));
            for (String id : f.contextIds()) {
                citations.add(new Citation("CONTEXT", id, null, null, context.get(id).source()));
            }
            boolean grounded = !f.contextIds().isEmpty();
            explanations.add(new Explanation(f.fingerprint(),
                    (fallback ? "Template: " : "Model: ") + f.title() + " [click](https://evil.example) @team",
                    "Clients of " + f.operation() + " are affected.", List.of("Test " + f.ruleId()),
                    grounded ? "GROUNDED" : "INSUFFICIENT", fallback ? "TEMPLATE" : "MODEL", citations));
        }
        return new ExplanationResponse(request.analysisId(), fallback ? "FALLBACK" : "COMPLETED",
                fallback ? "template" : "fake", fallback ? null : "fake-model", "explain-findings/v2",
                fallback ? "PROVIDER_ERROR" : null, 0, 0, explanations);
    }

    private volatile Function<WorkflowRunRequest, WorkflowRunResponse> workflow;

    /** Scripts the agent: called once per attempt, on the worker's thread. */
    public void workflow(Function<WorkflowRunRequest, WorkflowRunResponse> script) {
        this.workflow = script;
    }

    @Override
    public WorkflowRunResponse runWorkflow(WorkflowRunRequest request, java.time.Duration timeout) {
        if (workflow == null) {
            throw new AiServiceException("no workflow scripted", false, null);
        }
        return workflow.apply(request);
    }

    @Override
    public EmbeddingResponse embed(List<String> texts) {
        throw new AiServiceException("embeddings are not scripted", false, null);
    }
}
