-- Apply before deploying Base. Never shrink an existing larger payload column.
DELIMITER //
BEGIN NOT ATOMIC
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_schema = DATABASE() AND table_name = 'm_outbox_event'
                 AND column_name = 'payload' AND data_type = 'text') THEN
        ALTER TABLE m_outbox_event MODIFY COLUMN payload MEDIUMTEXT NOT NULL;
    END IF;
END//
DELIMITER ;
