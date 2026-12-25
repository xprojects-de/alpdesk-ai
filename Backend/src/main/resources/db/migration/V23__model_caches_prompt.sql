-- Bedrock chat models: whether the agent loop's rounds are sent with a cache point (Bedrock's explicit prompt caching).
-- Claude and Amazon Nova take one; a model without it (Qwen, Llama, Mistral, ...) refuses the whole request. On for
-- the models there are, so nothing changes for them; a new model says it itself.
ALTER TABLE ai_model ADD COLUMN caches_prompt BOOLEAN NOT NULL DEFAULT TRUE;
