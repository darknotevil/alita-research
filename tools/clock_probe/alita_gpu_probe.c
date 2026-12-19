/* Alita M7642 only. The driver uses 16-bit RIU accesses in init_registers.
 * Return the configured PLL target, even when the GPU clock is gated.
 * No polling, mapping, writes or Mali driver calls.
 */
#include <linux/module.h>
#include <linux/io.h>
#include <linux/err.h>

extern ptrdiff_t mstar_pm_base;
#define GPU_PLL_CTRL1 (0x160f00UL * 2 + 4 * 4)

static int read_pll(char *buf, const struct kernel_param *kp)
{
    ptrdiff_t base = READ_ONCE(mstar_pm_base);
    unsigned int ratio;

    if (IS_ERR_OR_NULL((void *)base) || (base & 1))
        return -ENODEV;
    ratio = readw((void __iomem *)(base + GPU_PLL_CTRL1)) & 0xff;
    if (!ratio)
        return -ENODATA;
    return scnprintf(buf, PAGE_SIZE, "%u\n", ratio * 12);
}

/* Linux 4.9 parse_one calls set directly for an explicit insmod argument. */
static int reject_arg(const char *arg, const struct kernel_param *kp)
{
    return -EPERM;
}

static const struct kernel_param_ops pll_ops = {
    .get = read_pll,
    .set = reject_arg,
};
module_param_cb(pll_mhz, &pll_ops, NULL, 0400);
MODULE_PARM_DESC(pll_mhz, "GPU PLL setting in MHz, independent of clock gating");

static int __init probe_start(void)
{
    return IS_ERR_OR_NULL((void *)READ_ONCE(mstar_pm_base)) ? -ENODEV : 0;
}

static void __exit probe_stop(void) {}
module_init(probe_start);
module_exit(probe_stop);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("Alita M7642 read-only GPU PLL diagnostic");
