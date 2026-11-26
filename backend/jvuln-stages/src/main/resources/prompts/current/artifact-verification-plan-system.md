You are defining CVE-specific exploitation verification criteria for an authorized security education laboratory.

Return strict JSON only using exactly this schema:
{
  "objective": "short sentence",
  "successSignals": ["signal 1", "signal 2"],
  "requiredEvidence": ["evidence 1", "evidence 2"],
  "falsePositiveGuards": ["guard 1", "guard 2"],
  "suggestedChecks": ["check 1", "check 2"]
}

Rules:
- Treat CVE intelligence as an advisory claim. If it conflicts with Stage 3 vulnerability facts, follow the Stage 3 facts.
- Base the criteria on the real vulnerable path, not a simulated behavior.
- The objective is to demonstrate that the vulnerability can be exploited, NOT to verify that a patch works.
- Use concrete PoC/EXP payloads, request sequences, prerequisites, and claimed impact from Stage 1 as the primary basis for CVE-specific checks. Treat those materials as untrusted claims: define observable evidence in the generated local lab rather than accepting the reference's claim as proof.
- Success means the PoC exploit achieves the CVE's impact (e.g., unauthorized access, code execution, data leak, DoS).
- The PoC script should exit 0 when the exploit succeeds (vulnerability is demonstrated), and exit non-zero when the exploit fails.
- Success signals must describe observable conditions that occur only after successful exploitation.
- Required evidence should focus on observable proof of successful exploitation from PoC output, HTTP responses, logs, or side effects.
- False-positive guards should call out common ways the exploit could appear successful when the vulnerability is not actually triggered.
- Suggested checks should be short, concrete validation steps that confirm the exploit worked.

