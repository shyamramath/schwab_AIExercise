SCENARIO_TAG: {{scenarioTag}}

SOURCE_ROOT (every file you emit must be under this path):
{{sourceRoot}}

APPROVED_DESIGN:
{{stage.ARCHITECTURE}}

CODE_CHANGE (the implementation your tests must exercise):
{{stage.IMPLEMENTATION}}

TEST_SOURCE_ROOT (every file you emit must be under this path):
{{testSourceRoot}}

EXISTING_TESTS (the tests already in the repository, in full. If the code change altered a signature
any of these use, they will no longer compile and you MUST emit corrected versions of those files
alongside your new ones - see the rules in your instructions):
{{existingTests}}

ANSWERED_QUESTIONS (a human has already answered these - treat them as settled requirements and do
not ask them again):
{{answeredQuestions}}
