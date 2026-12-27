package sample;

import org.springframework.web.bind.annotation.*;

/** 订单管理 */
@RestController
@RequestMapping("/api/orders")
public class OrderController {
    private OrderService service;
    private static final int LIMIT = 100;

    /** 创建订单 */
    @PostMapping
    public String create(@RequestBody String code) {
        // 拒绝空订单
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("缺少订单号");
        }
        // 检查是否已经受理
        if (service.exists(code)) {
            return "duplicate";
        } else {
            service.create(code);
        }
        return "ok";
    }

    /** 按编号查询 */
    @GetMapping("/{id}")
    public String detail(@PathVariable long id) {
        return service.find(id);
    }

    // 批量导入
    @RequestMapping(method = RequestMethod.POST, path = "/batch")
    public int batch(@RequestBody String[] codes) {
        int accepted = 0;
        if (codes.length > LIMIT) {
            throw new IllegalArgumentException("数量超限");
        }
        // 按输入顺序处理
        for (String code : codes) {
            if (code == null) continue;
            service.create(code);
            accepted++;
        }
        return accepted;
    }

    @DeleteMapping("/{id}")
    public void cancel(@PathVariable long id) {
        service.cancel(id);
    }

    private interface OrderService {
        boolean exists(String code);
        void create(String code);
        void cancel(long id);
        String find(long id);
    }
}
