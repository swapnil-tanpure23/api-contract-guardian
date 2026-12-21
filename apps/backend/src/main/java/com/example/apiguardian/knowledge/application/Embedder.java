package com.example.apiguardian.knowledge.application;

import java.util.List;

/** Port: text → normalized vectors. {@link #model()} is stored with every vector; models are never mixed. */
public interface Embedder {

    String model();

    List<float[]> embed(List<String> texts);
}
