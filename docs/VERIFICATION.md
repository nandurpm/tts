# Tamil Voice Studio 1.3.1 verification

The same Gemini Direct synthesis path serves voice auditions and full scripts. The primary request now uses Google's default unary audio format, which is WAV. After a compatible request rejection it tries the alternative Gemini speech endpoint. The selected voice, transcript and delivery instructions are carried over. Raw PCM responses are wrapped in a WAV header for playback. Invalid-key responses are identified without resubmitting the request.

Verification uses simulated Google responses, including a rejected primary request followed by successful raw PCM synthesis. The reported phone error only identified a rejected request. No live Gemini account was configured in the verification environment, so the original rejection reason and delivery on the user's phone remain unconfirmed.
