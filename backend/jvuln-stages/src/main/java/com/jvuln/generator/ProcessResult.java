package com.jvuln.generator;

class ProcessResult {
    final int exitCode;
    final String output;
    final boolean outputTruncated;

    ProcessResult(int exitCode, String output) {
        this(exitCode, output, false);
    }

    ProcessResult(int exitCode, String output, boolean outputTruncated) {
        this.exitCode = exitCode;
        this.output = output;
        this.outputTruncated = outputTruncated;
    }
}
