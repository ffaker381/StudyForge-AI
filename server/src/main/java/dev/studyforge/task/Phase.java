package dev.studyforge.task;

public enum Phase {
    PARSE("ANALYZING"),
    MERGE("ANALYZING"),
    PLAN("ANALYZING"),
    GENERATE("GENERATING"),
    VALIDATE("VALIDATING"),
    EXPORT("EXPORTING");

    final String projectState;

    Phase(String projectState) {
        this.projectState = projectState;
    }
}
