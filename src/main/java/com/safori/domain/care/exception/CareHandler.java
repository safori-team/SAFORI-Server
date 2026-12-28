package com.safori.domain.care.exception;

import com.safori.common.exception.BaseErrorCode;
import com.safori.common.exception.ErrorStatus;
import com.safori.common.exception.GeneralException;

public class CareHandler extends GeneralException {

    public static final GeneralException RECIPIENT_ALREADY_REGISTERED =
            new CareHandler(ErrorStatus.CARE_RECIPIENT_ALREADY_REGISTERED);
    public static final GeneralException RECIPIENT_INACTIVE =
            new CareHandler(ErrorStatus.CARE_RECIPIENT_INACTIVE);
    public static final GeneralException WORKER_NOT_ASSIGNABLE =
            new CareHandler(ErrorStatus.CARE_WORKER_NOT_ASSIGNABLE);
    public static final GeneralException GUARDIAN_NOT_LINKABLE =
            new CareHandler(ErrorStatus.CARE_GUARDIAN_NOT_LINKABLE);
    public static final GeneralException GUARDIAN_ALREADY_LINKED =
            new CareHandler(ErrorStatus.CARE_GUARDIAN_ALREADY_LINKED);

    public static final GeneralException RECIPIENT_NOT_FOUND =
            new CareHandler(ErrorStatus.CARE_RECIPIENT_NOT_FOUND);

    public static final GeneralException RECORD_NOT_FOUND =
            new CareHandler(ErrorStatus.CARE_RECORD_NOT_FOUND);
    public static final GeneralException RECORD_NOT_PROCESSABLE =
            new CareHandler(ErrorStatus.CARE_RECORD_NOT_PROCESSABLE);

    public static final GeneralException JOURNAL_INVALID_SELECTION =
            new CareHandler(ErrorStatus.CARE_JOURNAL_INVALID_SELECTION);
    public static final GeneralException JOURNAL_DUPLICATE_REQUEST =
            new CareHandler(ErrorStatus.CARE_JOURNAL_DUPLICATE_REQUEST);
    public static final GeneralException JOURNAL_NOT_FOUND =
            new CareHandler(ErrorStatus.CARE_JOURNAL_NOT_FOUND);
    public static final GeneralException NOT_CURRENT_WORKER =
            new CareHandler(ErrorStatus.CARE_NOT_CURRENT_WORKER);
    public static final GeneralException JOURNAL_INVALID_PERIOD =
            new CareHandler(ErrorStatus.CARE_JOURNAL_INVALID_PERIOD);

    public CareHandler(BaseErrorCode code) {
        super(code);
    }
}
