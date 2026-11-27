-- Per-account Email OTP requirement and per-challenge OTP send counter (anti-spam).

ALTER TABLE account
    ADD COLUMN email_otp_required boolean NOT NULL DEFAULT false;

ALTER TABLE auth_challenge
    ADD COLUMN send_count integer NOT NULL DEFAULT 0 CHECK (send_count >= 0);
