package org.assemblyengine.gates;

import com.google.errorprone.CompilationTestHelper;
import org.junit.jupiter.api.Test;

/// Checks which string literals count as holding a requirement id.
class RequirementIdLiteralTest {
  @Test
  void refusesALiteralThatHoldsAnId() {
    CompilationTestHelper.newInstance(RequirementIdLiteral.class, getClass())
        .addSourceLines(
            "Ids.java",
            """
            class Ids {
              // BUG: Diagnostic contains: requirement id
              static final String RULE = "R-INDEX-4";
              // BUG: Diagnostic contains: requirement id
              static final String SENTENCE = "the store breaks R-RCPT-175: not canonical";
              // BUG: Diagnostic contains: requirement id
              static final String GOAL = "QG-3";
              // BUG: Diagnostic contains: requirement id
              static final String SCENARIO = "see QS-12 for the loop";
              // BUG: Diagnostic contains: requirement id
              static final String TEXT_BLOCK = \"\"\"
                  a line
                  R-SYNC-9 on the next
                  \"\"\";
            }
            """)
        .doTest();
  }

  @Test
  void acceptsTextThatOnlyLooksLikeAnId() {
    CompilationTestHelper.newInstance(RequirementIdLiteral.class, getClass())
        .addSourceLines(
            "Words.java",
            """
            class Words {
              static final String NO_NUMBER = "R-INDEX-";
              static final String NO_AREA = "R-4";
              static final String LOWER = "r-index-4";
              static final String LEADING_ZERO = "R-INDEX-0";
              static final String INSIDE_A_WORD = "BAR-INDEX-4";
              static final String RECEIPT = "r-000000000001";
              static final char LETTER = 'R';
              static final int NUMBER = 4;
            }
            """)
        .doTest();
  }
}
