# Instructions for AI coding tools

## Keep the chatbot's knowledge base up to date

NORA, the in-app assistant, answers users only from the YAML files in
`backend/src/main/resources/ai-knowledge/`. It cannot see the code. When behaviour changes and these
files do not, NORA gives users wrong instructions.

**Whenever your change affects what a user can see or do, update the knowledge base in the same commit.
Do this without being asked, for features and bug fixes alike.** That includes:

- a page, tab, button, field, step or label added, renamed, moved or removed
- a rule, limit, validation, error message, status or calculation
- who can see, do or approve something
- a notification or email

Refactoring, styling, tests and performance work that users would not notice need no update.

### How

1. Search `ai-knowledge/` for the feature, including its old labels and wording. More than one file may
   mention it.
2. Correct every statement that is no longer true, and raise that unit's `version` by 1. Keep its
   `knowledgeId`. Add a unit if the feature has none, and delete a unit if the feature is gone.
3. Describe what the finished code does, not the ticket or the plan. Write for the people using the app:
   no class names, endpoints, permission codes or ticket numbers. Never include secrets or real people's
   data.
4. For a new, renamed or moved page, also update `ai-knowledge/pages/registry.yaml`.
5. Run the free checks (no AI calls):
   `cd backend && mvn test -Dtest='KnowledgeBaseIntegrityTest,AiEvaluationSetTest,PageRegistryParityTest'`
6. In your final message, say which knowledge units you changed, or that none were needed and why.

Do not re-index. A Super Admin does that from the API Usage page after the deploy.

The format and writing rules are in `docs/ai-assistant/knowledge-authoring.md`. Read it before adding a unit.
