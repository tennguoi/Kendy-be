package com.example.KendyDigital.service.bank.impl;

import com.example.KendyDigital.dto.finance.response.AdminBankTransactionResponse;
import com.example.KendyDigital.model.bank.BankTransaction;
import com.example.KendyDigital.model.bank.BankTransactionStatus;
import com.example.KendyDigital.repository.BankTransactionRepository;
import com.example.KendyDigital.repository.specification.BankTransactionSpecifications;
import com.example.KendyDigital.service.bank.AdminBankTxQueryService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AdminBankTxQueryServiceImpl implements AdminBankTxQueryService {
    private final BankTransactionRepository bankTransactionRepository;

    public AdminBankTxQueryServiceImpl(BankTransactionRepository bankTransactionRepository) {
        this.bankTransactionRepository = bankTransactionRepository;
    }

    @Transactional(readOnly = true)
    public List<AdminBankTransactionResponse> listBankTransactions(BankTransactionStatus status) {
        return listBankTransactions(status, null, null, 0, 100);
    }

    @Transactional(readOnly = true)
    public List<AdminBankTransactionResponse> listBankTransactions(BankTransactionStatus status,
            Instant fromDate, Instant toDate, int page, int size) {
        List<BankTransaction> transactions = status == null
                ? bankTransactionRepository.findAllByOrderByReceivedAtDesc(paged(page, size))
                : bankTransactionRepository.findAllByStatusOrderByReceivedAtDesc(status, paged(page, size));
        return transactions.stream().map(AdminBankTransactionResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<AdminBankTransactionResponse> listBankTransactions(BankTransactionStatus status, Integer limit) {
        return listBankTransactions(status, null, null, 0, limit == null ? 100 : limit);
    }

    @Transactional(readOnly = true)
    public List<AdminBankTransactionResponse> searchBankTransactions(String query, BankTransactionStatus status,
            Instant fromDate, Instant toDate, int page, int size) {
        String normalizedQuery = normalizeQuery(query);
        List<BankTransaction> transactions = bankTransactionRepository.findAll(
                BankTransactionSpecifications.searchAdmin(normalizedQuery, status),
                paged(page, size)).getContent();
        return transactions.stream().map(AdminBankTransactionResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<AdminBankTransactionResponse> searchBankTransactions(String query, BankTransactionStatus status,
            Integer limit) {
        return searchBankTransactions(query, status, null, null, 0, limit == null ? 100 : limit);
    }

    @Transactional(readOnly = true)
    public AdminBankTransactionResponse getBankTransaction(UUID bankTransactionId) {
        return bankTransactionRepository.findByPublicId(bankTransactionId)
                .map(AdminBankTransactionResponse::from)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bank transaction not found"));
    }

    private PageRequest paged(int page, int size) {
        return PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, 200)));
    }

    private String normalizeQuery(String query) {
        return query == null || query.isBlank() ? null : query.trim();
    }
}
