-- Step-up Email OTP freshness rule per campaign: when > 0, voters need a recent otp_verified_at claim to vote.

ALTER TABLE campaign
    ADD COLUMN otp_max_age_seconds integer NOT NULL DEFAULT 0 CHECK (otp_max_age_seconds BETWEEN 0 AND 2592000);
