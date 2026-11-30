package com.example.KendyDigital.service.bank;

import com.example.KendyDigital.dto.finance.response.AdminBankTransactionResponse;
import com.example.KendyDigital.model.bank.BankTransactionStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AdminBankTxQueryService {
    List<AdminBankTransactionResponse> listBankTransactions(BankTransactionStatus status);
    List<AdminBankTransactionResponse> listBankTransactions(BankTransactionStatus status, Instant fromDate, Instant toDate, int page, int size);
    List<AdminBankTransactionResponse> listBankTransactions(BankTransactionStatus status, Integer limit);
    List<AdminBankTransactionResponse> searchBankTransactions(String query, BankTransactionStatus status, Instant fromDate, Instant toDate, int page, int size);
    List<AdminBankTransactionResponse> searchBankTransactions(String query, BankTransactionStatus status, Integer limit);
    AdminBankTransactionResponse getBankTransaction(UUID bankTransactionId);
}
